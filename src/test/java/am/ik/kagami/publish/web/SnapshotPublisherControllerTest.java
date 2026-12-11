package am.ik.kagami.publish.web;

import am.ik.kagami.mockserver.MockServer;
import am.ik.kagami.mockserver.MockServer.Response;
import am.ik.kagami.publish.SnapshotPassthroughStats;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests for the transparent SNAPSHOT repository passthrough.
 */
@SpringBootTest(properties = { "kagami.publish.targets.central.username=test-user",
		"kagami.publish.targets.central.token=test-token",
		"kagami.publish.targets.central.allowed-namespaces=com.example" })
@AutoConfigureMockMvc
@WithMockUser(username = "publisher", authorities = "artifacts:publish")
class SnapshotPublisherControllerTest {

	private static final String UPSTREAM = "/repository/maven-snapshots";

	private static final MockServer CENTRAL = new MockServer(0);

	private static final Path STORAGE = Path.of(System.getProperty("java.io.tmpdir"))
		.resolve("kagami-snapshot-test-" + System.nanoTime());

	static {
		CENTRAL.run();
	}

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		String url = "http://127.0.0.1:" + CENTRAL.port();
		registry.add("kagami.publish.targets.central.base-url", () -> url);
		// No trailing slash: the join must add one
		registry.add("kagami.publish.targets.central.snapshots-url", () -> url + UPSTREAM);
		registry.add("kagami.storage.path", STORAGE::toString);
	}

	@AfterAll
	static void stop() {
		CENTRAL.close();
	}

	@Autowired
	MockMvc mockMvc;

	@Autowired
	SnapshotPassthroughStats stats;

	@Test
	void putSnapshotJarIsForwardedWithUpstreamCredentials() throws Exception {
		CENTRAL.reset();
		long uploadsBefore = this.stats.uploads();
		byte[] jar = "jar-content".getBytes(StandardCharsets.UTF_8);
		String path = UPSTREAM + "/com/example/demo/1.0.0-SNAPSHOT/demo-1.0.0-20260101.120000-1.jar";
		String expectedBasic = "Basic "
				+ Base64.getEncoder().encodeToString("test-user:test-token".getBytes(StandardCharsets.UTF_8));
		CENTRAL.PUT(path, request -> {
			assertThat(request.header("Authorization")).isEqualTo(expectedBasic);
			assertThat(request.header("Content-Type")).isEqualTo("application/java-archive");
			assertThat(request.body()).isEqualTo(jar);
			return new Response(204, "", Map.of());
		});

		this.mockMvc
			.perform(put("/api/v1/publisher/snapshots/com/example/demo/1.0.0-SNAPSHOT/demo-1.0.0-20260101.120000-1.jar")
				.contentType("application/java-archive")
				.content(jar)
				.with(csrf()))
			.andExpect(status().isNoContent());
		assertThat(this.stats.uploads()).isEqualTo(uploadsBefore + 1);
		assertThat(this.stats.lastUploadAt()).isNotNull();
	}

	@Test
	void putMetadataIsAcceptedAtVersionAndArtifactLevel() throws Exception {
		CENTRAL.reset();
		CENTRAL
			.PUT(UPSTREAM + "/com/example/demo/1.0.0-SNAPSHOT/maven-metadata.xml",
					request -> new Response(201, "", Map.of()))
			.PUT(UPSTREAM + "/com/example/demo/maven-metadata.xml", request -> new Response(201, "", Map.of()));

		this.mockMvc
			.perform(put("/api/v1/publisher/snapshots/com/example/demo/1.0.0-SNAPSHOT/maven-metadata.xml")
				.contentType("text/xml")
				.content("<metadata/>")
				.with(csrf()))
			.andExpect(status().isCreated());
		this.mockMvc
			.perform(put("/api/v1/publisher/snapshots/com/example/demo/maven-metadata.xml").contentType("text/xml")
				.content("<metadata/>")
				.with(csrf()))
			.andExpect(status().isCreated());
	}

	@Test
	void putReleaseVersionIsRejectedWithoutCallingUpstream() throws Exception {
		CENTRAL.reset();
		AtomicInteger calls = new AtomicInteger();
		CENTRAL.PUT(UPSTREAM + "/com/example/demo/1.0.0/demo-1.0.0.jar", request -> {
			calls.incrementAndGet();
			return new Response(201, "", Map.of());
		});

		this.mockMvc
			.perform(put("/api/v1/publisher/snapshots/com/example/demo/1.0.0/demo-1.0.0.jar").contentType("text/plain")
				.content("jar")
				.with(csrf()))
			.andExpect(status().isBadRequest());
		assertThat(calls).hasValue(0);
	}

	@Test
	void putOutsideTheAllowedNamespacesIsRejected() throws Exception {
		CENTRAL.reset();
		this.mockMvc
			.perform(put("/api/v1/publisher/snapshots/org/other/demo/1.0.0-SNAPSHOT/demo-1.0.0-20260101.120000-1.jar")
				.contentType("text/plain")
				.content("jar")
				.with(csrf()))
			.andExpect(status().isForbidden());
	}

	@Test
	void unsupportedMethodIsRejected() throws Exception {
		this.mockMvc
			.perform(
					post("/api/v1/publisher/snapshots/com/example/demo/1.0.0-SNAPSHOT/maven-metadata.xml").with(csrf()))
			.andExpect(status().isMethodNotAllowed());
	}

	@Test
	void prefixesMetadataProbeIsAnsweredLocally() throws Exception {
		CENTRAL.reset();
		AtomicInteger calls = new AtomicInteger();
		CENTRAL.GET(UPSTREAM + "/.meta/prefixes.txt", request -> {
			calls.incrementAndGet();
			return new Response(200, "com.example=central", Map.of());
		});

		this.mockMvc.perform(get("/api/v1/publisher/snapshots/.meta/prefixes.txt")).andExpect(status().isNotFound());
		assertThat(calls).hasValue(0);
	}

	@Test
	void getStreamsTheUpstreamBodyAndForwardsRelevantHeaders() throws Exception {
		CENTRAL.reset();
		CENTRAL.GET(UPSTREAM + "/com/example/demo/1.0.0-SNAPSHOT/maven-metadata.xml", request -> new Response(200,
				"<metadata/>", Map.of("Content-Type", "text/xml", "ETag", "\"v1\"", "Set-Cookie", "session=secret")));

		this.mockMvc.perform(get("/api/v1/publisher/snapshots/com/example/demo/1.0.0-SNAPSHOT/maven-metadata.xml"))
			.andExpect(status().isOk())
			.andExpect(content().string("<metadata/>"))
			.andExpect(header().string("Content-Type", "text/xml"))
			.andExpect(header().string("ETag", "\"v1\""))
			.andExpect(header().doesNotExist("Set-Cookie"));
	}

}
