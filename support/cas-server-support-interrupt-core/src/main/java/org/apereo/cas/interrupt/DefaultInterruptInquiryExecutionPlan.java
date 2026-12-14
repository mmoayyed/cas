package org.apereo.cas.interrupt;

import module java.base;
import org.apereo.cas.util.spring.beans.BeanSupplier;
import lombok.Getter;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;

/**
 * This is {@link DefaultInterruptInquiryExecutionPlan}.
 * <p>
 * The inquirers are returned as an ordered copy, since logins and the interrupts endpoint read them at the same time;
 * sorting the registered list in place on every read failed a concurrent reader with a
 * {@link ConcurrentModificationException}.
 *
 * @author Misagh Moayyed
 * @since 6.0.0
 */
@Getter
public class DefaultInterruptInquiryExecutionPlan implements InterruptInquiryExecutionPlan {
    private final List<InterruptInquirer> interruptInquirers = new CopyOnWriteArrayList<>();

    @Override
    public void registerInterruptInquirer(final InterruptInquirer inquirer) {
        if (BeanSupplier.isNotProxy(inquirer)) {
            interruptInquirers.add(inquirer);
        }
    }

    @Override
    public List<InterruptInquirer> getInterruptInquirers() {
        return interruptInquirers.stream().sorted(AnnotationAwareOrderComparator.INSTANCE).toList();
    }
}
