package org.apereo.cas.scim.v2;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.configuration.model.support.scim.ScimProperties;
import org.apereo.cas.configuration.model.support.scim.ScimProvisioningProperties;
import org.apereo.cas.scim.v2.access.DefaultScimService;
import org.apereo.cas.scim.v2.provisioning.ScimPrincipalAttributeMapper;
import org.apereo.cas.scim.v2.provisioning.ScimPrincipalProvisioner;
import com.sun.net.httpserver.HttpServer;
import de.captaingoldfish.scim.sdk.common.constants.HttpHeader;
import de.captaingoldfish.scim.sdk.common.constants.ResourceTypeNames;
import de.captaingoldfish.scim.sdk.common.constants.SchemaUris;
import de.captaingoldfish.scim.sdk.common.resources.Group;
import de.captaingoldfish.scim.sdk.common.resources.User;
import de.captaingoldfish.scim.sdk.common.resources.multicomplex.Member;
import de.captaingoldfish.scim.sdk.common.utils.JsonHelper;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link ScimServiceGroupMembersTests}.
 *
 * @author Jerome LELEU
 * @since 8.1.0
 */
@Tag("SCIM")
class ScimServiceGroupMembersTests {
    private static final String USER_ID = "scim_user_01";

    private static final String OTHER_USER_ID = "scim_user_02";

    @Test
    void verifyHostnameVerificationIsNotDisabled() {
        val scimService = new DefaultScimService(new ScimProperties().setTarget("https://scim.example.org/scim/v2"));
        val requestBuilder = scimService.getScimRequestBuilder(Optional.empty());
        assertNull(requestBuilder.getScimClientConfig().getHostnameVerifier());
    }

    @Test
    void verifyGroupUpdatePreservesExistingMembersAndAddsMissingMembers() throws Exception {
        val existingGroup = Group.builder()
            .id("scim_group_01")
            .displayName("Engineering")
            .members(List.of(
                Member.builder()
                    .value(USER_ID)
                    .display("CAS User")
                    .type(ResourceTypeNames.USER)
                    .ref("https://scim.example.org/scim/v2/Users/" + USER_ID)
                    .build(),
                Member.builder()
                    .value(OTHER_USER_ID)
                    .display("Other User")
                    .type(ResourceTypeNames.USER)
                    .build()))
            .build();
        val existingGroups = """
            {"schemas": ["%s"], "totalResults": 1, "startIndex": 1, "itemsPerPage": 1, "Resources": [%s]}
            """.formatted(SchemaUris.LIST_RESPONSE_URI, existingGroup);

        val updatedGroup = new AtomicReference<String>();
        val server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            var body = existingGroups;
            if (HttpMethod.PUT.matches(exchange.getRequestMethod())) {
                body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                updatedGroup.set(body);
            }
            val response = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add(HttpHeader.CONTENT_TYPE_HEADER, HttpHeader.SCIM_CONTENT_TYPE);
            exchange.sendResponseHeaders(HttpStatus.OK.value(), response.length);
            try (val output = exchange.getResponseBody()) {
                output.write(response);
            }
        });
        server.start();
        try {
            val properties = new ScimProperties().setTarget("http://127.0.0.1:%s".formatted(server.getAddress().getPort()));
            val scimService = new DefaultScimService(properties);
            val newMember = Member.builder().value("scim_user_03").type(ResourceTypeNames.USER).build();
            val group = Group.builder()
                .displayName("Engineering")
                .members(List.of(Member.builder().value(USER_ID).type(ResourceTypeNames.USER).build(), newMember, newMember))
                .build();
            assertTrue(scimService.createOrUpdateGroups(scimService.getScimRequestBuilder(Optional.empty()), group));

            val members = JsonHelper.readJsonDocument(updatedGroup.get(), Group.class).getMembers();
            assertTrue(members.containsAll(existingGroup.getMembers()), members::toString);
            assertTrue(members.contains(newMember));
            assertEquals(3, members.size());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void verifyProvisioningUpdatesEveryGroupOfTheUser() throws Exception {
        val user = User.builder().id(USER_ID).userName("casuser").build();
        val formerGroup = Group.builder().id("former_group").displayName("Former").build();
        val created = new ConcurrentSkipListSet<String>();
        val patched = new ConcurrentLinkedQueue<String>();
        val server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            val path = exchange.getRequestURI().getPath();
            val query = URLDecoder.decode(Objects.requireNonNullElse(exchange.getRequestURI().getRawQuery(), "-"), StandardCharsets.UTF_8);
            val request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            val method = HttpMethod.valueOf(exchange.getRequestMethod());
            if (HttpMethod.POST.equals(method)) {
                created.add(JsonHelper.readJsonDocument(request, Group.class).getDisplayName().orElseThrow());
            } else if (HttpMethod.PATCH.equals(method)) {
                patched.add(path);
            }
            val body = HttpMethod.GET.equals(method)
                ? listOf(path.contains("Users") ? user.toString() : query.contains("members.value") ? formerGroup.toString() : null)
                : path.contains("Users") ? user.toString() : formerGroup.toString();
            val response = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add(HttpHeader.CONTENT_TYPE_HEADER, HttpHeader.SCIM_CONTENT_TYPE);
            exchange.sendResponseHeaders(HttpMethod.POST.equals(method) ? HttpStatus.CREATED.value() : HttpStatus.OK.value(), response.length);
            try (val output = exchange.getResponseBody()) {
                output.write(response);
            }
        });
        server.start();
        try {
            val names = IntStream.range(0, 20).mapToObj("Group-%02d"::formatted).toList();
            val mapper = mock(ScimPrincipalAttributeMapper.class);
            when(mapper.forGroups(any(), any())).thenReturn(names.stream().map(name -> Group.builder().displayName(name).build()).toList());
            val properties = new ScimProvisioningProperties();
            properties.setTarget("http://127.0.0.1:%s".formatted(server.getAddress().getPort()));
            val provisioner = new ScimPrincipalProvisioner(properties, mapper);
            assertTrue(provisioner.provision(CoreAuthenticationTestUtils.getPrincipal("casuser"),
                CoreAuthenticationTestUtils.getCredentialsWithSameUsernameAndPassword("casuser")));
            assertEquals(names, List.copyOf(created));
            assertEquals(List.of("/Groups/former_group"), List.copyOf(patched));
        } finally {
            server.stop(0);
        }
    }

    private static String listOf(final @Nullable String resource) {
        return """
            {"schemas": ["%s"], "totalResults": %s, "startIndex": 1, "itemsPerPage": 1, "Resources": [%s]}
            """.formatted(SchemaUris.LIST_RESPONSE_URI, resource == null ? 0 : 1, Objects.requireNonNullElse(resource, StringUtils.EMPTY));
    }
}
