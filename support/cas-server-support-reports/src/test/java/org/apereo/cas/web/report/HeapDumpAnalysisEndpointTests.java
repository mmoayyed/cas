package org.apereo.cas.web.report;

import module java.base;
import com.sun.management.HotSpotDiagnosticMXBean;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import java.lang.management.ManagementFactory;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link HeapDumpAnalysisEndpointTests}.
 *
 * @author Misagh Moayyed
 * @since 8.0.0
 */
@TestPropertySource(properties = "management.endpoint.heapDumpAnalysis.access=UNRESTRICTED")
@Tag("ActuatorEndpoint")
@ResourceLock("heapDumpAnalysis")
class HeapDumpAnalysisEndpointTests extends AbstractCasEndpointTests {

    @Test
    void verifyOperation(@TempDir final Path directory) throws Throwable {
        val hprof = generateHeapDump(directory);
        try (val inputStream = Files.newInputStream(hprof)) {
            val file = new MockMultipartFile("file", "sample.hprof",
                MediaType.APPLICATION_OCTET_STREAM_VALUE, inputStream);
            mockMvc.perform(multipart("/actuator/heapDumpAnalysis")
                    .file(file)
                    .queryParam("top", "3")
                    .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.classCount").value(greaterThan(0)))
                .andExpect(jsonPath("$.instanceCount").value(greaterThan(0)))
                .andExpect(jsonPath("$.classesByInstanceCount.length()").value(allOf(greaterThan(0), lessThanOrEqualTo(3))))
                .andExpect(jsonPath("$.classesByInstanceCount[0].className").isString())
                .andExpect(jsonPath("$.classesByInstanceCount[0].instanceCount").value(greaterThan(0)))
                .andExpect(jsonPath("$.classesByShallowSize.length()").value(allOf(greaterThan(0), lessThanOrEqualTo(3))))
                .andExpect(jsonPath("$.classesByShallowSize[0].className").isString())
                .andExpect(jsonPath("$.classesByShallowSize[0].shallowSizeBytes").value(greaterThanOrEqualTo(0)))
                .andExpect(jsonPath("$.retainedSizes").value(false))
                .andExpect(jsonPath("$.classesByShallowSize[0].retainedSizeBytes").value(-1));
        }
    }

    @Test
    void verifyCurrentHeap() throws Throwable {
        mockMvc.perform(post("/actuator/heapDumpAnalysis/current")
                .queryParam("top", "3")
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.classCount").value(greaterThan(0)))
            .andExpect(jsonPath("$.instanceCount").value(greaterThan(0)))
            .andExpect(jsonPath("$.retainedSizes").value(false))
            .andExpect(jsonPath("$.classesByInstanceCount.length()").value(allOf(greaterThan(0), lessThanOrEqualTo(3))))
            .andExpect(jsonPath("$.classesByShallowSize[0].className").isString())
            .andExpect(jsonPath("$.classesByShallowSize[0].shallowSizeBytes").value(greaterThan(0)))
            .andExpect(jsonPath("$.classesByShallowSize[0].retainedSizeBytes").value(-1))
            .andExpect(jsonPath("$.classesByShallowSize[0].retainedToShallowRatio").value(-1.0D));
    }

    @Test
    void verifyCurrentHeapWithRetainedSizes() throws Throwable {
        mockMvc.perform(post("/actuator/heapDumpAnalysis/current")
                .queryParam("top", "3")
                .queryParam("retained", "true")
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.retainedSizes").value(true))
            .andExpect(jsonPath("$.classesByShallowSize.length()").value(allOf(greaterThan(0), lessThanOrEqualTo(3))))
            .andExpect(jsonPath("$.classesByShallowSize[0].retainedSizeBytes").value(greaterThan(0)));
    }

    @Test
    void verifyCurrentHeapWithUnreachableObjects() throws Throwable {
        mockMvc.perform(post("/actuator/heapDumpAnalysis/current")
                .queryParam("top", "2")
                .queryParam("live", "false")
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.classCount").value(greaterThan(0)))
            .andExpect(jsonPath("$.instanceCount").value(greaterThan(0)))
            .andExpect(jsonPath("$.retainedSizes").value(false))
            .andExpect(jsonPath("$.classesByInstanceCount.length()").value(allOf(greaterThan(0), lessThanOrEqualTo(2))))
            .andExpect(jsonPath("$.classesByShallowSize.length()").value(allOf(greaterThan(0), lessThanOrEqualTo(2))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1"})
    void verifyTopBelowOneIsRefused(final String top) throws Throwable {
        mockMvc.perform(post("/actuator/heapDumpAnalysis/current")
                .queryParam("top", top)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest());
        val file = new MockMultipartFile("file", "sample.hprof", MediaType.APPLICATION_OCTET_STREAM_VALUE, new byte[]{1});
        mockMvc.perform(multipart("/actuator/heapDumpAnalysis")
                .file(file)
                .queryParam("top", top)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest());
    }

    @Test
    void verifyClassHistogramWithModules() {
        val histogram = """
            12345:
             num     #instances         #bytes  class name (module)
            -------------------------------------------------------
               1:        120385        9648112  [B (java.base@25)
               2:         96210        2309040  java.lang.String (java.base@25)
               3:          4021         225176  org.apereo.cas.Example
            Total        220616       12182328
            """;
        val entries = HeapDumpAnalysisEndpoint.readClassHistogram(histogram);
        assertEquals(3, entries.size());
        assertEquals("[B", entries.getFirst().className());
        assertEquals("java.lang.String", entries.get(1).className());
        assertEquals(96210, entries.get(1).instanceCount());
        assertEquals(2309040, entries.get(1).shallowSizeBytes());
        assertEquals(24, entries.get(1).averageShallowSizeBytes());
        assertEquals(-1, entries.get(1).retainedSizeBytes());
        assertEquals("org.apereo.cas.Example", entries.get(2).className());
    }

    private static Path generateHeapDump(final Path directory) throws Exception {
        val hprof = directory.resolve("sample.hprof");
        val heapDumpBean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        assertNotNull(heapDumpBean);
        heapDumpBean.dumpHeap(hprof.toAbsolutePath().toString(), true);
        return hprof;
    }
}
