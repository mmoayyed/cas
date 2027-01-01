package org.apereo.cas.configuration.metadata;

import module java.base;
import org.apereo.cas.configuration.support.DurationCapable;
import org.apereo.cas.configuration.support.ExpressionLanguageCapable;
import org.apereo.cas.configuration.support.RegularExpressionCapable;
import org.apereo.cas.configuration.support.RelaxedPropertyNames;
import org.apereo.cas.configuration.support.RequiredProperty;
import org.apereo.cas.configuration.support.RequiresModule;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.Nulls;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LiteralStringValueExpr;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.ClassUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jooq.lambda.Unchecked;
import org.springframework.boot.configurationmetadata.ConfigurationMetadataProperty;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.ReflectionUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * This is {@link ConfigurationMetadataGenerator}.
 * This class is invoked by the build during the finalization of the compile phase.
 * Its job is to scan the generated configuration metadata and produce metadata
 * for settings that the build process is unable to parse. Specifically,
 * this includes fields that are of collection type (indexed) where the inner type is an
 * externalized class.
 * <p>
 * Example:
 * {@code
 * private var list = new ArrayList<>()
 * }
 * The generator additionally describes groups, lists the values of enum settings as hints,
 * and writes the facts CAS declares about its settings, such as
 * their module or whether they are required, to {@link CasConfigurationMetadata#FILE_NAME} next to the output file.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@Slf4j
public class ConfigurationMetadataGenerator {
    private static final ObjectMapper MAPPER = JsonMapper.builderWithJackson2Defaults()
        .changeDefaultNullHandling(handler -> handler.withValueNulls(Nulls.SKIP).withContentNulls(Nulls.SKIP))
        .changeDefaultPropertyInclusion(handler -> handler.withValueInclusion(JsonInclude.Include.NON_EMPTY)
            .withContentInclusion(JsonInclude.Include.NON_EMPTY))
        .defaultPrettyPrinter(new DefaultPrettyPrinter())
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        .configure(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS, true)
        .findAndAddModules()
        .build();

    private static final ObjectMapper CAS_METADATA_MAPPER = JsonMapper.builder()
        .changeDefaultPropertyInclusion(handler -> handler.withValueInclusion(JsonInclude.Include.NON_DEFAULT))
        .build();

    private static final String DEPRECATED_TAG = "@deprecated";

    private static final Pattern NESTED_TYPE_PATTERN1 = Pattern.compile("java\\.util\\.\\w+<(org\\.apereo\\.cas\\..+)>");

    private static final Pattern NESTED_TYPE_PATTERN2 = Pattern.compile("java\\.util\\.(List|Set)<(.+Properties)>");

    private static final Pattern MAP_TYPE_STRING_KEY_OBJECT_PATTERN =
        Pattern.compile("java\\.util\\.Map<java\\.lang\\.String,\\s*(org\\.apereo\\.cas\\..+)>");

    private static final Pattern NESTED_CLASS_PATTERN = Pattern.compile("(.+)\\$(\\w+)");

    private final File inputSpringConfigurationMetadata;
    private final File outputSpringConfigurationMetadata;
    private final File projectDirectory;
    private final Map<String, CompilationUnit> compilationUnits = new HashMap<>();

    public ConfigurationMetadataGenerator(final File inputSpringConfigurationMetadata,
                                          final File outputSpringConfigurationMetadata) {
        this.inputSpringConfigurationMetadata = inputSpringConfigurationMetadata;
        this.outputSpringConfigurationMetadata = outputSpringConfigurationMetadata;
        this.projectDirectory = inputSpringConfigurationMetadata.getParentFile().getParentFile()
            .getParentFile().getParentFile().getParentFile().getParentFile();
    }

    /**
     * Main.
     *
     * @param args the args
     * @throws Exception the exception
     */
    public static void main(final String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: ConfigurationMetadataGenerator <input-file> <output-file>");
        }
        val inputSpringConfigurationMetadata = new File(args[0]);
        val outputSpringConfigurationMetadata = new File(args[1]);
        LOGGER.info("Input configuration file: [{}], Output configuration file [{}]", inputSpringConfigurationMetadata, outputSpringConfigurationMetadata);
        val generator = new ConfigurationMetadataGenerator(inputSpringConfigurationMetadata, outputSpringConfigurationMetadata);
        generator.adjustConfigurationMetadata();
    }

    protected void adjustConfigurationMetadata() throws Exception {
        if (!inputSpringConfigurationMetadata.exists()) {
            throw new RuntimeException("Could not locate file " + inputSpringConfigurationMetadata.getCanonicalPath());
        }
        LOGGER.info("Project directory [{}]", projectDirectory);
        StaticJavaParser.getParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25);
        val metadata = (ObjectNode) MAPPER.readTree(inputSpringConfigurationMetadata);
        val properties = readItems(metadata, "properties");
        val groups = readItems(metadata, "groups");

        processMappableProperties(properties, groups);
        processNestedTypes(properties, groups);
        processNestedEnumProperties(properties, groups);
        processTopLevelEnumTypes(properties);
        processGroups(properties, groups);
        processDeprecatedProperties(properties);

        val settings = collectSettings(properties, groups);
        removeNestedConfigurationPropertyGroups(properties, groups);

        metadata.set("properties", writeItems(properties));
        metadata.set("groups", writeItems(groups));
        metadata.set("hints", MAPPER.valueToTree(collectValueHints(properties)));
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(outputSpringConfigurationMetadata, metadata);

        val names = properties.stream().map(ConfigurationMetadataProperty::getName).collect(Collectors.toSet());
        val casMetadata = new CasConfigurationMetadata(collectGroups(groups),
            settings.stream().filter(setting -> names.contains(setting.name())).toList());
        val outputCasConfigurationMetadata = new File(outputSpringConfigurationMetadata.getParentFile(),
            CasConfigurationMetadata.FILE_NAME);
        CAS_METADATA_MAPPER.writeValue(outputCasConfigurationMetadata, casMetadata);
    }

    private static List<ConfigurationMetadataProperty> readItems(final JsonNode metadata, final String items) {
        return MAPPER.readerFor(new TypeReference<ArrayList<ConfigurationMetadataProperty>>() {
        }).readValue(metadata.required(items));
    }

    /**
     * The result leaves out the source type of each item on purpose: Spring Boot reads settings
     * that have one by their short name, while CAS looks up its settings by their full name.
     */
    private static ArrayNode writeItems(final List<ConfigurationMetadataProperty> items) {
        val results = MAPPER.createArrayNode();
        items.stream()
            .collect(Collectors.toMap(ConfigurationMetadataProperty::getName, Function.identity(), (_, second) -> second, TreeMap::new))
            .values()
            .forEach(item -> {
                val node = (ObjectNode) MAPPER.valueToTree(item);
                node.remove("hints");
                results.add(node);
            });
        return results;
    }

    /**
     * Collect the values of settings that only accept a known set, as Spring Boot value hints.
     *
     * @param properties the properties
     * @return the hints, ordered by the name of the setting
     */
    protected static Collection<ConfigurationMetadataHint> collectValueHints(final List<ConfigurationMetadataProperty> properties) {
        return properties
            .stream()
            .filter(property -> !property.getHints().getValueHints().isEmpty())
            .map(property -> {
                val hint = new ConfigurationMetadataHint();
                hint.setName(property.getName());
                hint.getValues().addAll(property.getHints().getValueHints());
                return hint;
            })
            .collect(Collectors.toMap(ConfigurationMetadataHint::getName, Function.identity(), (_, second) -> second, TreeMap::new))
            .values();
    }

    /**
     * Collect the facts CAS declares about each setting through annotations.
     * The build fails when the class of a setting names no module. Settings of types shared between
     * features, such as signing keys or connection pools, are reported for the nearest enclosing
     * feature module rather than the core module of the type, or the library module that features share, such as
     * {@code cas-server-support-ldap-core}, since that is the module to include to use them.
     *
     * @param properties the properties
     * @param groups     the groups
     * @return the settings, ordered by name
     */
    protected static Collection<CasConfigurationMetadata.Setting> collectSettings(final List<ConfigurationMetadataProperty> properties,
                                                                                  final List<ConfigurationMetadataProperty> groups) {
        val groupTypes = indexGroupTypes(groups);
        val settings = new TreeMap<String, CasConfigurationMetadata.Setting>();
        properties.forEach(property -> {
            val groupName = getEnclosingGroupName(property.getName());
            val clazz = groupTypes.get(groupName.toLowerCase(Locale.ENGLISH));
            if (clazz != null) {
                val module = findFeatureModule(groupName, groupTypes);
                val field = findField(clazz, property.getName());
                final Predicate<Class<? extends java.lang.annotation.Annotation>> declares =
                    annotation -> field.filter(candidate -> candidate.isAnnotationPresent(annotation)).isPresent();
                settings.put(property.getName(), new CasConfigurationMetadata.Setting(property.getName(),
                    module.name(), module.automated(), clazz.getCanonicalName(),
                    declares.test(RequiredProperty.class),
                    declares.test(DurationCapable.class),
                    declares.test(ExpressionLanguageCapable.class),
                    declares.test(RegularExpressionCapable.class)));
            }
        });
        return settings.values();
    }

    private static List<CasConfigurationMetadata.Group> collectGroups(final List<ConfigurationMetadataProperty> groups) {
        val groupTypes = indexGroupTypes(groups);
        return groups
            .stream()
            .map(ConfigurationMetadataProperty::getName)
            .filter(name -> groupTypes.containsKey(name.toLowerCase(Locale.ENGLISH)))
            .distinct()
            .sorted()
            .flatMap(name -> findRequiresModule(groupTypes.get(name.toLowerCase(Locale.ENGLISH)))
                .map(module -> new CasConfigurationMetadata.Group(name, module.name(), module.automated()))
                .stream())
            .toList();
    }

    private static Map<String, Class<?>> indexGroupTypes(final List<ConfigurationMetadataProperty> groups) {
        val results = new HashMap<String, Class<?>>();
        groups.stream()
            .filter(group -> group.getType().startsWith("org.apereo.cas"))
            .forEach(Unchecked.consumer(group ->
                results.put(group.getName().toLowerCase(Locale.ENGLISH), ClassUtils.getClass(group.getType()))));
        return results;
    }

    private static String getEnclosingGroupName(final String name) {
        return StringUtils.substringBeforeLast(removeCollectionNotation(name), ".");
    }

    private static String removeCollectionNotation(final String name) {
        return Strings.CS.removeEnd(Strings.CS.removeEnd(name, ".[key]"), "[]");
    }

    private static Optional<Field> findField(final Class<?> clazz, final String propertyName) {
        val shortName = StringUtils.substringAfterLast(removeCollectionNotation(propertyName), ".");
        return RelaxedPropertyNames.forCamelCase(shortName).getValues()
            .stream()
            .map(name -> ReflectionUtils.findField(clazz, name))
            .filter(Objects::nonNull)
            .findFirst();
    }

    private static RequiresModule findFeatureModule(final String groupName, final Map<String, Class<?>> groupTypes) {
        val clazz = groupTypes.get(groupName.toLowerCase(Locale.ENGLISH));
        val module = findRequiresModule(clazz)
            .orElseThrow(() -> new IllegalStateException(clazz.getCanonicalName() + " is missing @RequiresModule"));
        return Stream.iterate(groupName, name -> name.contains("."), ConfigurationMetadataGenerator::getEnclosingGroupName)
            .map(name -> groupTypes.get(name.toLowerCase(Locale.ENGLISH)))
            .filter(Objects::nonNull)
            .flatMap(type -> findRequiresModule(type).stream())
            .filter(candidate -> !candidate.automated() && !candidate.name().endsWith("-core"))
            .findFirst()
            .orElse(module);
    }

    private static Optional<RequiresModule> findRequiresModule(final Class<?> clazz) {
        return Stream.<Class<?>>iterate(clazz, Objects::nonNull, Class::getEnclosingClass)
            .map(type -> type.getAnnotation(RequiresModule.class))
            .filter(Objects::nonNull)
            .findFirst();
    }

    /**
     * Describe each group with the documentation of the field that holds it, and
     * mark the settings of a group as deprecated when that field is.
     *
     * @param properties the properties
     * @param groups     the groups
     */
    protected void processGroups(final List<ConfigurationMetadataProperty> properties,
                                 final List<ConfigurationMetadataProperty> groups) {
        val groupTypes = indexGroupTypes(groups);
        groups.forEach(group -> Optional.ofNullable(groupTypes.get(getEnclosingGroupName(group.getName()).toLowerCase(Locale.ENGLISH)))
            .flatMap(clazz -> findField(clazz, group.getName()))
            .flatMap(this::findFieldDeclaration)
            .ifPresent(field -> {
                field.getJavadoc()
                    .map(javadoc -> javadoc.getDescription().toText())
                    .filter(StringUtils::isNotBlank)
                    .ifPresent(group::setDescription);
                if (field.isAnnotationPresent(Deprecated.class)) {
                    properties.stream()
                        .filter(property -> property.getName().startsWith(group.getName() + '.'))
                        .filter(property -> property.getDeprecation() == null)
                        .forEach(property -> property.setDeprecation(ConfigurationMetadataPropertyCreator.toDeprecation(field)));
                }
            }));
    }

    private Optional<FieldDeclaration> findFieldDeclaration(final Field field) {
        val declaringClass = field.getDeclaringClass();
        val typePath = ConfigurationMetadataClassSourceLocator.buildTypeSourcePath(projectDirectory.getPath(), declaringClass.getName());
        return compilationUnits.computeIfAbsent(typePath, Unchecked.function(path -> StaticJavaParser.parse(new File(path))))
            .findAll(ClassOrInterfaceDeclaration.class)
            .stream()
            .filter(type -> type.getNameAsString().equals(declaringClass.getSimpleName()))
            .findFirst()
            .flatMap(type -> type.getFieldByName(field.getName()));
    }

    /**
     * Move the deprecation note that Spring Boot leaves at the end of a description to the reason of the deprecation.
     *
     * @param properties the properties
     */
    protected static void processDeprecatedProperties(final List<ConfigurationMetadataProperty> properties) {
        properties.stream()
            .filter(property -> property.getDeprecation() != null)
            .filter(property -> Strings.CS.contains(property.getDescription(), DEPRECATED_TAG))
            .forEach(property -> {
                property.getDeprecation().setReason(StringUtils.substringAfter(property.getDescription(), DEPRECATED_TAG).trim());
                property.setDescription(StringUtils.substringBefore(property.getDescription(), DEPRECATED_TAG).trim());
            });
    }

    protected static void removeNestedConfigurationPropertyGroups(final List<ConfigurationMetadataProperty> properties,
                                                                  final List<ConfigurationMetadataProperty> groups) {
        var it = properties.iterator();
        while (it.hasNext()) {
            var entry = it.next();
            try {
                val propName = StringUtils.substringAfterLast(entry.getName(), ".");
                val groupName = StringUtils.substringBeforeLast(entry.getName(), ".");
                val res = groups
                    .stream()
                    .filter(g -> Strings.CI.equals(g.getName(), groupName))
                    .findFirst();
                if (res.isPresent()) {
                    var grp = res.get();
                    val className = grp.getType();
                    val clazz = ClassUtils.getClass(className);

                    val names = RelaxedPropertyNames.forCamelCase(propName);
                    names.getValues().forEach(Unchecked.consumer(name -> {
                        val f = ReflectionUtils.findField(clazz, name);
                        if (f != null && f.isAnnotationPresent(NestedConfigurationProperty.class)) {
                            it.remove();
                        }
                    }));
                }
            } catch (final Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    protected void processMappableProperties(final List<ConfigurationMetadataProperty> properties,
                                             final List<ConfigurationMetadataProperty> groups) {
        val pendingProperties = new ArrayDeque<>(properties);
        val propertyNames = properties.stream()
            .map(ConfigurationMetadataProperty::getName)
            .collect(Collectors.toSet());
        val groupNames = groups.stream()
            .map(ConfigurationMetadataProperty::getName)
            .collect(Collectors.toSet());

        while (!pendingProperties.isEmpty()) {
            val property = pendingProperties.removeFirst();
            try {
                val matcher = MAP_TYPE_STRING_KEY_OBJECT_PATTERN.matcher(property.getType());
                if (matcher.matches()) {
                    val valueType = matcher.group(1);

                    val typePath = ConfigurationMetadataClassSourceLocator.buildTypeSourcePath(projectDirectory.getCanonicalPath(), valueType);
                    val typeFile = new File(typePath);

                    if (typeFile.exists()) {
                        val parser = new ConfigurationMetadataUnitParser(projectDirectory.getCanonicalPath());
                        if (!property.getName().endsWith(".[key]")) {
                            propertyNames.remove(property.getName());
                            property.setName(property.getName().concat(".[key]"));
                            propertyNames.add(property.getName());
                        }
                        property.setId(property.getName());
                        val collectedProps = new HashSet<ConfigurationMetadataProperty>();
                        val collectedGroups = new HashSet<ConfigurationMetadataProperty>();
                        parser.parseCompilationUnit(collectedProps, collectedGroups, property, typePath,
                            valueType, false);
                        collectedProps.stream()
                            .filter(prop -> propertyNames.add(prop.getName()))
                            .forEach(prop -> {
                                properties.add(prop);
                                pendingProperties.addLast(prop);
                            });
                        collectedGroups.stream()
                            .filter(group -> groupNames.add(group.getName()))
                            .forEach(groups::add);
                    } else {
                        throw new RuntimeException(typePath + " does not exist");
                    }
                }
            } catch (final Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    protected void processNestedEnumProperties(final List<ConfigurationMetadataProperty> properties,
                                               final List<ConfigurationMetadataProperty> groups)
            throws Exception {
        val propertiesToProcess = properties.stream()
            .filter(e -> {
                val matcher = NESTED_CLASS_PATTERN.matcher(e.getType());
                return matcher.matches();
            })
            .collect(Collectors.toSet());

        for (val prop : propertiesToProcess) {

            val matcher = NESTED_CLASS_PATTERN.matcher(prop.getType());
            if (!matcher.matches()) {
                throw new RuntimeException("Unable to find a match for " + prop.getType());
            }

            val parent = matcher.group(1);
            val innerType = matcher.group(2);
            var typePath = ConfigurationMetadataClassSourceLocator.buildTypeSourcePath(projectDirectory.getCanonicalPath(), parent);

            try {
                TypeDeclaration<?> primaryType = null;
                if (typePath.contains("$")) {
                    val innerClass = StringUtils.substringBetween(typePath, "$", ".");
                    typePath = Strings.CI.remove(typePath, '$' + innerClass);
                    val cu = StaticJavaParser.parse(new File(typePath));
                    for (val type : cu.getTypes()) {
                        for (val member : type.getMembers()) {
                            if (member.isClassOrInterfaceDeclaration()) {
                                val name = member.asClassOrInterfaceDeclaration().getNameAsString();
                                if (name.equals(innerClass)) {
                                    primaryType = member.asClassOrInterfaceDeclaration();
                                    break;
                                }
                            }
                        }
                    }
                } else {
                    val cu = StaticJavaParser.parse(new File(typePath));
                    primaryType = cu.getPrimaryType().orElseThrow();
                }

                Objects.requireNonNull(primaryType).getMembers()
                    .stream()
                    .peek(member -> {
                        if (member.isFieldDeclaration()) {
                            var fieldDecl = member.asFieldDeclaration();
                            var variable = fieldDecl.getVariable(0);

                            if (variable.getInitializer().isPresent()) {
                                var beginIndex = prop.getName().lastIndexOf('.');
                                var propShortName = beginIndex != -1 ? prop.getName().substring(beginIndex + 1) : prop.getName();
                                var names = RelaxedPropertyNames.forCamelCase(variable.getNameAsString()).getValues();
                                if (names.contains(propShortName)) {
                                    variable.getInitializer().ifPresent(expression -> {
                                        val value = switch (expression) {
                                            case final LiteralStringValueExpr expr -> expr.getValue();
                                            case final BooleanLiteralExpr expr -> expr.getValue();
                                            case final FieldAccessExpr expr -> expr.getNameAsString();
                                            default -> null;
                                        };
                                        prop.setDefaultValue(value);
                                    });
                                }
                            }
                        }
                    })
                    .filter(member -> {
                        if (member.isEnumDeclaration()) {
                            val enumMem = member.asEnumDeclaration();
                            return enumMem.getNameAsString().equals(innerType);
                        }
                        if (member.isClassOrInterfaceDeclaration()) {
                            val typeName = member.asClassOrInterfaceDeclaration();
                            return typeName.getNameAsString().equals(innerType);
                        }
                        return false;
                    })
                    .forEach(member -> {
                        if (member.isEnumDeclaration()) {
                            val enumMem = member.asEnumDeclaration();
                            val builder = ConfigurationMetadataPropertyCreator.collectJavadocsEnumFields(prop, enumMem);
                            prop.setDescription(builder.toString());
                        }
                        if (member.isClassOrInterfaceDeclaration()) {
                            val typeName = member.asClassOrInterfaceDeclaration();
                            typeName.getFields()
                                .stream()
                                .filter(Predicate.not(FieldDeclaration::isStatic))
                                .forEach(field -> {
                                    val resultProps = new HashSet<ConfigurationMetadataProperty>();
                                    val resultGroups = new HashSet<ConfigurationMetadataProperty>();

                                    val creator = new ConfigurationMetadataPropertyCreator(
                                        false, resultProps, resultGroups, parent);
                                    creator.createConfigurationProperty(field, prop.getName());

                                    groups.addAll(resultGroups);
                                    properties.addAll(resultProps);
                                });
                        }
                    });
            } catch (final Exception ex) {
                throw new RuntimeException(ex);
            }
        }
    }


    protected void processTopLevelEnumTypes(final List<ConfigurationMetadataProperty> properties) throws Exception {
        for (val property : properties) {
            var typePath = ConfigurationMetadataClassSourceLocator.buildTypeSourcePath(projectDirectory.getCanonicalPath(), property.getType());
            var typeFile = new File(typePath);
            if (!typeFile.exists() && !property.getType().contains(".")) {
                val clazz = ConfigurationMetadataClassSourceLocator.findClassBySimpleNameInPackage(property.getType(), "org.apereo.cas");
                if (clazz.isPresent()) {
                    typePath = ConfigurationMetadataClassSourceLocator.buildTypeSourcePath(projectDirectory.getCanonicalPath(), clazz.get().getName());
                    typeFile = new File(typePath);
                }
            }

            if (typeFile.exists()) {
                val cu = StaticJavaParser.parse(new File(typePath));
                for (val type : cu.getTypes()) {
                    if (type.isEnumDeclaration()) {
                        val enumMem = type.asEnumDeclaration();
                        val builder = ConfigurationMetadataPropertyCreator.collectJavadocsEnumFields(property, enumMem);
                        property.setDescription(builder.toString());
                    }
                }
            }
        }
    }

    /**
     * Describe the settings inside lists and sets of nested types. The group of each element has the type
     * of the element, even when the element inherits all of its settings from a parent type.
     *
     * @param properties the properties
     * @param groups     the groups
     * @throws Exception if a source file cannot be read
     */
    protected void processNestedTypes(final List<ConfigurationMetadataProperty> properties,
                                      final List<ConfigurationMetadataProperty> groups)
            throws Exception {
        val pendingProperties = new ArrayDeque<>(properties);
        val propertyNames = properties.stream()
            .map(ConfigurationMetadataProperty::getName)
            .collect(Collectors.toSet());
        val groupNames = groups.stream()
            .map(ConfigurationMetadataProperty::getName)
            .collect(Collectors.toSet());
        LOGGER.trace("Processing nested configuration types...");
        while (!pendingProperties.isEmpty()) {
            val property = pendingProperties.removeFirst();
            var indexBrackets = false;
            var typeName = StringUtils.EMPTY;

            if (NESTED_TYPE_PATTERN1.matcher(property.getType()).matches()) {
                val matcher = NESTED_TYPE_PATTERN1.matcher(property.getType());
                indexBrackets = matcher.matches();
                typeName = matcher.group(1);
            } else if (NESTED_TYPE_PATTERN2.matcher(property.getType()).matches()) {
                val matcher = NESTED_TYPE_PATTERN2.matcher(property.getType());
                indexBrackets = matcher.matches();
                typeName = matcher.group(2);
                val result = ConfigurationMetadataClassSourceLocator.findClassBySimpleNameInPackage(typeName, "org.apereo.cas");
                if (result.isPresent()) {
                    typeName = result.get().getName();
                }
            }

            if (!typeName.isEmpty()) {
                val typePath = ConfigurationMetadataClassSourceLocator.buildTypeSourcePath(projectDirectory.getCanonicalPath(), typeName);
                LOGGER.debug("Matched Type [{}], Property [{}], Type: [{}], Path [{}]",
                    typeName, property.getName(), property.getType(), typePath);
                val collectedProps = new HashSet<ConfigurationMetadataProperty>();
                val collectedGroups = new HashSet<ConfigurationMetadataProperty>();
                val parser = new ConfigurationMetadataUnitParser(projectDirectory.getCanonicalPath());
                parser.parseCompilationUnit(collectedProps, collectedGroups, property, typePath, typeName, indexBrackets);
                val elementType = typeName;
                collectedGroups.stream()
                    .filter(group -> group.getName().equals(property.getName() + "[]"))
                    .forEach(group -> group.setType(elementType));
                collectedProps.stream()
                    .filter(prop -> propertyNames.add(prop.getName()))
                    .forEach(prop -> {
                        properties.add(prop);
                        pendingProperties.addLast(prop);
                    });
                collectedGroups.stream()
                    .filter(group -> groupNames.add(group.getName()))
                    .forEach(groups::add);
            }
        }
    }
}
