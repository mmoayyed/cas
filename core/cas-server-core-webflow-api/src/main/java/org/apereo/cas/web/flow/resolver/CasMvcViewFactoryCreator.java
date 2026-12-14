package org.apereo.cas.web.flow.resolver;

import module java.base;
import org.apereo.cas.web.support.WebUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.binding.convert.ConversionService;
import org.springframework.binding.expression.Expression;
import org.springframework.binding.expression.ExpressionParser;
import org.springframework.binding.mapping.MappingResults;
import org.springframework.binding.mapping.impl.DefaultMapper;
import org.springframework.http.HttpMethod;
import org.springframework.util.ReflectionUtils;
import org.springframework.validation.MessageCodesResolver;
import org.springframework.web.servlet.View;
import org.springframework.webflow.core.collection.LocalParameterMap;
import org.springframework.webflow.engine.builder.BinderConfiguration;
import org.springframework.webflow.execution.RequestContext;
import org.springframework.webflow.mvc.builder.MvcViewFactoryCreator;
import org.springframework.webflow.mvc.servlet.ServletMvcView;
import org.springframework.webflow.mvc.servlet.ServletMvcViewFactory;
import org.springframework.webflow.mvc.view.AbstractMvcView;
import org.springframework.webflow.mvc.view.AbstractMvcViewFactory;
import org.springframework.webflow.mvc.view.FlowViewResolver;
import org.springframework.webflow.validation.WebFlowMessageCodesResolver;

/**
 * This is {@link CasMvcViewFactoryCreator}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@Slf4j
public class CasMvcViewFactoryCreator extends MvcViewFactoryCreator {
    @Override
    protected AbstractMvcViewFactory createMvcViewFactory(final Expression viewId,
                                                          final ExpressionParser expressionParser,
                                                          final ConversionService conversionService,
                                                          final BinderConfiguration binderConfiguration) {
        val field = ReflectionUtils.findField(MvcViewFactoryCreator.class, "flowViewResolver", FlowViewResolver.class);
        Objects.requireNonNull(field).trySetAccessible();
        val flowViewResolver = (FlowViewResolver) ReflectionUtils.getField(field, this);
        return new CasServletMvcViewFactory(viewId, flowViewResolver,
            expressionParser, conversionService, binderConfiguration,
            new WebFlowMessageCodesResolver());
    }

    private static class CasServletMvcViewFactory extends ServletMvcViewFactory {

        CasServletMvcViewFactory(final Expression viewId,
                                 final FlowViewResolver viewResolver,
                                 final ExpressionParser expressionParser,
                                 final ConversionService conversionService,
                                 final BinderConfiguration binderConfiguration,
                                 final MessageCodesResolver messageCodesResolver) {
            super(viewId, viewResolver, expressionParser, conversionService,
                binderConfiguration, messageCodesResolver);
        }

        @Override
        protected AbstractMvcView createMvcView(final View view, final RequestContext context) {
            return new CasServletMvcView(view, context);
        }
    }

    private static class CasServletMvcView extends ServletMvcView {

        CasServletMvcView(final View view, final RequestContext context) {
            super(view, context);
        }

        /**
         * Determine the event submitted to the view.
         * An event sent as a request parameter is only accepted with {@code POST},
         * so a form cannot be submitted by {@code GET} where nothing counts or throttles it;
         * the view is then rendered again with nothing bound.
         *
         * @param context the request context
         * @return the event id, or null if there is none or it was refused
         */
        @Override
        protected @Nullable String determineEventId(final RequestContext context) {
            val request = WebUtils.getHttpServletRequestFromExternalWebflowContext(context);
            val eventId = super.determineEventId(context);
            if (StringUtils.isBlank(eventId)) {
                return (String) request.getAttribute("_eventId");
            }
            if (HttpMethod.POST.matches(request.getMethod())) {
                return eventId;
            }
            LOGGER.warn("Refusing a form submission sent with [{}]; forms only accept POST", request.getMethod());
            return null;
        }

        @Override
        protected MappingResults bind(final Object model) {
            val initialMappingResults = super.bind(model);

            if (initialMappingResults.getAllResults().isEmpty() && !initialMappingResults.hasErrorResults()) {
                val mapper = new DefaultMapper();
                val request = WebUtils.getHttpServletRequestFromExternalWebflowContext(getRequestContext());
                val spliterator = Spliterators.spliteratorUnknownSize(request.getAttributeNames().asIterator(), 0);

                val parameterNames = new LocalParameterMap(StreamSupport.stream(spliterator, false)
                    .filter(attribute -> !attribute.contains("."))
                    .filter(attribute -> Objects.nonNull(request.getAttribute(attribute)))
                    .collect(Collectors.toMap(Function.identity(), request::getAttribute)));
                
                addModelBindings(mapper, parameterNames.asMap().keySet(), model);
                return mapper.map(parameterNames, model);
            }
            return initialMappingResults;
        }

    }
}
