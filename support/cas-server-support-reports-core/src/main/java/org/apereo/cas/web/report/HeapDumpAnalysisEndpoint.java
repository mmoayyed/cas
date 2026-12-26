package org.apereo.cas.web.report;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.spring.RestActuatorReadOperation;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import com.sun.management.HotSpotDiagnosticMXBean;
import io.swagger.v3.oas.annotations.Operation;
import lombok.val;
import org.apache.commons.io.FileUtils;
import org.netbeans.lib.profiler.heap.HeapFactory;
import org.netbeans.lib.profiler.heap.JavaClass;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;
import javax.management.ObjectName;
import java.lang.management.ManagementFactory;

/**
 * This is {@link HeapDumpAnalysisEndpoint}.
 *
 * @author Misagh Moayyed
 * @since 8.0.0
 */
@Endpoint(id = "heapDumpAnalysis", defaultAccess = Access.NONE)
public class HeapDumpAnalysisEndpoint extends BaseCasRestActuatorEndpoint {
    private static final Pattern HISTOGRAM_ROW = Pattern.compile("^\\s*\\d+:\\s+(\\d+)\\s+(\\d+)\\s+(\\S+)");

    private final Lock analysisLock = new ReentrantLock();

    public HeapDumpAnalysisEndpoint(final CasConfigurationProperties casProperties,
                                    final ConfigurableApplicationContext applicationContext) {
        super(casProperties, applicationContext);
    }

    /**
     * Analyze an uploaded heap dump. The dump is copied into a temporary directory, which also holds what the analysis
     * writes next to it, and the directory is deleted afterwards. One heap dump is analyzed at a time; another request
     * meanwhile is refused as a conflict. Retained sizes need the dominators of the whole heap, which takes minutes on a
     * large heap, so they are worked out only when asked for.
     *
     * @param top      how many classes to list, at least one
     * @param retained whether to work out the retained size of each class
     * @param file     the heap dump
     * @return the analysis, a bad request when fewer than one class is asked for, or a conflict while another heap
     *     dump is analyzed
     * @throws Exception the exception
     */
    @RestActuatorReadOperation
    @PostMapping(consumes = {
        MediaType.APPLICATION_OCTET_STREAM_VALUE,
        MediaType.MULTIPART_FORM_DATA_VALUE
    }, produces = {
        MediaType.APPLICATION_JSON_VALUE,
        MediaType.APPLICATION_YAML_VALUE,
        MEDIA_TYPE_SPRING_BOOT_V2_JSON,
        MEDIA_TYPE_SPRING_BOOT_V3_JSON,
        MEDIA_TYPE_CAS_YAML
    })
    @Operation(summary = "Analyze the provided file")
    public ResponseEntity<HeapDumpAnalysis> analyze(
        @RequestParam(defaultValue = "100") final int top,
        @RequestParam(defaultValue = "false") final boolean retained,
        @RequestPart("file") final MultipartFile file)
            throws Exception {
        if (top < 1) {
            return ResponseEntity.badRequest().build();
        }
        if (!analysisLock.tryLock()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        Path directory = null;
        try {
            directory = Files.createTempDirectory("cas-heapdump");
            val hprof = directory.resolve("heapdump.hprof");
            try (val inputStream = file.getInputStream()) {
                Files.copy(inputStream, hprof, StandardCopyOption.REPLACE_EXISTING);
            }
            return ResponseEntity.ok(analyzeHeapDump(hprof, top, retained));
        } finally {
            if (directory != null) {
                FileUtils.deleteQuietly(directory.toFile());
            }
            analysisLock.unlock();
        }
    }

    /**
     * Analyze the heap of this server. Without retained sizes, the class histogram of the running JVM is read, as
     * {@code jcmd GC.class_histogram} prints it, which takes no heap dump and answers in seconds. With retained sizes, a
     * heap dump is taken into a temporary file, analyzed and deleted, so the dump never leaves the server; working out
     * the dominators of the whole heap can take minutes. One analysis runs at a time; another request meanwhile is
     * refused as a conflict.
     *
     * @param top      how many classes to list, at least one
     * @param live     whether to count only the objects still reachable
     * @param retained whether to take a heap dump and work out the retained size of each class
     * @return the analysis, a bad request when fewer than one class is asked for, or a conflict while another heap
     *     dump is analyzed
     * @throws Exception the exception
     */
    @RestActuatorReadOperation
    @PostMapping(path = "/current", produces = {
        MediaType.APPLICATION_JSON_VALUE,
        MediaType.APPLICATION_YAML_VALUE,
        MEDIA_TYPE_SPRING_BOOT_V2_JSON,
        MEDIA_TYPE_SPRING_BOOT_V3_JSON,
        MEDIA_TYPE_CAS_YAML
    })
    @Operation(summary = "Take a heap dump of this server and analyze it")
    public ResponseEntity<HeapDumpAnalysis> analyzeCurrent(
        @RequestParam(defaultValue = "100") final int top,
        @RequestParam(defaultValue = "true") final boolean live,
        @RequestParam(defaultValue = "false") final boolean retained)
            throws Exception {
        if (top < 1) {
            return ResponseEntity.badRequest().build();
        }
        if (!analysisLock.tryLock()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        Path directory = null;
        try {
            if (!retained) {
                return ResponseEntity.ok(analyzeClassHistogram(top, live));
            }
            directory = Files.createTempDirectory("cas-heapdump");
            val hprof = directory.resolve("heapdump.hprof");
            ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).dumpHeap(hprof.toString(), live);
            return ResponseEntity.ok(analyzeHeapDump(hprof, top, true));
        } finally {
            if (directory != null) {
                FileUtils.deleteQuietly(directory.toFile());
            }
            analysisLock.unlock();
        }
    }

    /**
     * The class histogram of the running JVM, read through the diagnostic command MBean without a heap dump. It knows
     * instances and shallow sizes only, so retained sizes are reported as unknown.
     *
     * @param top  how many classes to list
     * @param live whether to count only the objects still reachable, which runs a full garbage collection first
     * @return the analysis
     * @throws Exception the exception
     */
    private static HeapDumpAnalysis analyzeClassHistogram(final int top, final boolean live) throws Exception {
        val arguments = live ? new String[0] : new String[]{"-all"};
        val histogram = (String) ManagementFactory.getPlatformMBeanServer().invoke(
            new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
            new Object[]{arguments}, new String[]{String[].class.getName()});
        val entries = readClassHistogram(histogram);
        val instanceCount = entries.stream().mapToLong(ClassHistogramEntry::instanceCount).sum();
        return new HeapDumpAnalysis(entries.size(), instanceCount,
            entries.stream().sorted(Comparator.comparingLong(ClassHistogramEntry::instanceCount).reversed()).limit(top).toList(),
            entries.stream().sorted(Comparator.comparingLong(ClassHistogramEntry::shallowSizeBytes).reversed()).limit(top).toList(),
            false);
    }

    /**
     * The rows of a class histogram as {@code jcmd GC.class_histogram} prints it: rank, instances, bytes and class
     * name, which may be followed by the module that defines the class, such as {@code java.lang.String (java.base@25)}.
     * The header and the total are not rows.
     *
     * @param histogram the class histogram
     * @return the entries, one per class
     */
    static List<ClassHistogramEntry> readClassHistogram(final String histogram) {
        return histogram
            .lines()
            .map(HISTOGRAM_ROW::matcher)
            .filter(Matcher::find)
            .map(row -> toEntry(row.group(3), Long.parseLong(row.group(1)), Long.parseLong(row.group(2)), -1L))
            .toList();
    }

    private static HeapDumpAnalysis analyzeHeapDump(final Path hprof, final int top, final boolean retained) throws Exception {
        val heap = HeapFactory.createHeap(hprof.toFile());
        val allClasses = (List<JavaClass>) heap.getAllClasses();
        val topByInstanceCount = topClasses(allClasses, top, Comparator.comparingLong(JavaClass::getInstancesCount).reversed(), retained);
        val topByShallowSize = topClasses(allClasses, top, Comparator.comparingLong(JavaClass::getAllInstancesSize).reversed(), retained);
        val instanceCount = allClasses
            .stream()
            .mapToLong(JavaClass::getInstancesCount)
            .sum();
        return new HeapDumpAnalysis(allClasses.size(), instanceCount, topByInstanceCount, topByShallowSize, retained);
    }

    private static List<ClassHistogramEntry> topClasses(
        final List<JavaClass> classes, final int topN, final Comparator<JavaClass> comparator, final boolean retained) {
        return classes
            .stream()
            .filter(clazz -> clazz.getInstancesCount() > 0)
            .sorted(comparator)
            .limit(topN)
            .map(clazz -> toEntry(clazz.getName(), clazz.getInstancesCount(), clazz.getAllInstancesSize(),
                retained ? getRetainedSizeByClass(clazz) : -1L))
            .toList();
    }

    /**
     * One row of the class histogram. A retained size below zero is unknown, and so are the figures made from it.
     *
     * @param className         the class name
     * @param instanceCount     the instances of the class
     * @param shallowSizeBytes  the shallow size of all instances
     * @param retainedSizeBytes the retained size of all instances, or below zero when unknown
     * @return the entry
     */
    private static ClassHistogramEntry toEntry(final String className, final long instanceCount,
                                               final long shallowSizeBytes, final long retainedSizeBytes) {
        val averageShallow = instanceCount == 0 ? 0 : shallowSizeBytes / instanceCount;
        if (retainedSizeBytes < 0) {
            return new ClassHistogramEntry(className, instanceCount, shallowSizeBytes, -1L, averageShallow, -1L, -1.0D);
        }
        val averageRetained = instanceCount == 0 ? 0 : retainedSizeBytes / instanceCount;
        val ratio = shallowSizeBytes == 0 ? 0.0D : (double) retainedSizeBytes / shallowSizeBytes;
        return new ClassHistogramEntry(
            className,
            instanceCount,
            shallowSizeBytes,
            retainedSizeBytes,
            averageShallow,
            averageRetained,
            ratio
        );
    }

    private static long getRetainedSizeByClass(final JavaClass clazz) {
        return FunctionUtils.doAndHandle(clazz::getRetainedSizeByClass, e -> -1L).get();
    }

    public record ClassHistogramEntry(
        String className,
        long instanceCount,
        long shallowSizeBytes,
        long retainedSizeBytes,
        long averageShallowSizeBytes,
        long averageRetainedSizeBytes,
        double retainedToShallowRatio) {
    }

    public record HeapDumpAnalysis(
        long classCount,
        long instanceCount,
        List<ClassHistogramEntry> classesByInstanceCount,
        List<ClassHistogramEntry> classesByShallowSize,
        boolean retainedSizes) {
    }
}
