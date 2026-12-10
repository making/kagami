package am.ik.kagami.publish.web;

import am.ik.kagami.mockserver.MockServer;
import am.ik.kagami.mockserver.MockServer.Response;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contract tests for the publisher endpoints, driven through the HTTP shapes that
 * {@code central-publishing-maven-plugin} uses.
 */
@SpringBootTest(properties = { "kagami.publish.poll-interval=10ms", "kagami.publish.targets.central.username=test-user",
		"kagami.publish.targets.central.token=test-token",
		"kagami.publish.targets.central.allowed-namespaces=com.example",
		"kagami.publish.targets.central.rate.permits-per-minute=6000",
		"kagami.publish.targets.central.retry.initial-delay=10ms",
		"kagami.publish.targets.central.retry.max-delay=50ms", "kagami.publish.targets.central.retry.max-attempts=5" })
@AutoConfigureMockMvc
@WithMockUser(username = "publisher", authorities = "artifacts:publish")
class PublisherControllerTest {

	private static final MockServer CENTRAL = new MockServer(0);

	private static final Path STORAGE = Path.of(System.getProperty("java.io.tmpdir"))
		.resolve("kagami-publish-test-" + System.nanoTime());

	static {
		CENTRAL.run();
	}

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("kagami.publish.targets.central.base-url", () -> "http://127.0.0.1:" + CENTRAL.port());
		registry.add("kagami.storage.path", STORAGE::toString);
	}

	@AfterAll
	static void stop() {
		CENTRAL.close();
	}

	@Autowired
	MockMvc mockMvc;

	@Test
	void uploadPublishesAndRepeatedUploadIsIdempotent() throws Exception {
		CENTRAL.reset();
		AtomicBoolean published = new AtomicBoolean();
		AtomicInteger uploads = new AtomicInteger();
		CENTRAL.POST("/api/v1/publisher/upload", request -> {
			assertThat(request.header("Authorization")).startsWith("UserToken ");
			assertThat(request.queryParam("name")).isEqualTo("Deployment");
			assertThat(request.queryParam("publishingType")).isEqualTo("AUTOMATIC");
			uploads.incrementAndGet();
			return new Response(201, "central-deployment-1", java.util.Map.of());
		})
			.POST("/api/v1/publisher/status",
					request -> Response.json(deploymentStatus(published.get() ? "PUBLISHED" : "VALIDATED")))
			.POST("/api/v1/publisher/deployment/central-deployment-1", request -> {
				published.set(true);
				return new Response(204, "", java.util.Map.of());
			});

		byte[] bundle = bundle("com/example/demo/1.0.0/demo-1.0.0.pom");
		String jobId = upload(bundle);

		await().pollInSameThread()
			.atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> this.mockMvc.perform(post("/api/v1/publisher/status").param("id", jobId).with(csrf()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deploymentState").value("PUBLISHED"))
				.andExpect(jsonPath("$.purls[0]").value("pkg:maven/com.example/demo@1.0.0")));

		// Uploading the same bundle again returns the same job and does not upload twice
		assertThat(upload(bundle)).isEqualTo(jobId);
		assertThat(uploads).hasValue(1);
	}

	@Test
	void uploadRetriesAfterTooManyRequests() throws Exception {
		CENTRAL.reset();
		AtomicBoolean published = new AtomicBoolean();
		AtomicInteger uploads = new AtomicInteger();
		CENTRAL.POST("/api/v1/publisher/upload", request -> {
			if (uploads.incrementAndGet() == 1) {
				return new Response(429, "Too Many Requests", java.util.Map.of("Retry-After", "0"));
			}
			return new Response(201, "central-deployment-2", java.util.Map.of());
		})
			.POST("/api/v1/publisher/status",
					request -> Response.json(deploymentStatus(published.get() ? "PUBLISHED" : "VALIDATED")))
			.POST("/api/v1/publisher/deployment/central-deployment-2", request -> {
				published.set(true);
				return new Response(204, "", java.util.Map.of());
			});

		String jobId = upload(bundle("com/example/retry/2.0.0/retry-2.0.0.pom"));

		await().pollInSameThread()
			.atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> this.mockMvc.perform(post("/api/v1/publisher/status").param("id", jobId).with(csrf()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deploymentState").value("PUBLISHED")));
		assertThat(uploads).hasValue(2);
	}

	@Test
	void uploadRejectsAnAlreadyPublishedCoordinate() throws Exception {
		CENTRAL.reset();
		AtomicBoolean published = new AtomicBoolean();
		CENTRAL.POST("/api/v1/publisher/upload", request -> new Response(201, "central-published", java.util.Map.of()))
			.POST("/api/v1/publisher/status",
					request -> Response.json(deploymentStatus(published.get() ? "PUBLISHED" : "VALIDATED")))
			.POST("/api/v1/publisher/deployment/central-published", request -> {
				published.set(true);
				return new Response(204, "", java.util.Map.of());
			});

		String jobId = upload(bundleWithContent("com/example/published/1.0.0/published-1.0.0.pom", "first"));
		awaitState(jobId, "PUBLISHED");

		// The same coordinate with a different bundle is immutable upstream
		this.mockMvc
			.perform(uploadRequest(bundleWithContent("com/example/published/1.0.0/published-1.0.0.pom", "second")))
			.andExpect(status().isConflict());
	}

	@Test
	void uploadRejectsPartialOverlapWithAnActiveDeployment() throws Exception {
		CENTRAL.reset();
		CENTRAL.POST("/api/v1/publisher/upload", request -> new Response(201, "central-overlap", java.util.Map.of()))
			.POST("/api/v1/publisher/status", request -> Response.json(deploymentStatus("PENDING")));

		upload(bundle("com/example/overlap-a/1.0.0/overlap-a-1.0.0.pom",
				"com/example/overlap-b/1.0.0/overlap-b-1.0.0.pom"));

		// The newer bundle drops overlap-a, so superseding the active job would lose it
		this.mockMvc.perform(uploadRequest(bundle("com/example/overlap-b/1.0.0/overlap-b-1.0.0.pom")))
			.andExpect(status().isConflict());
	}

	@Test
	void uploadSupersedesAnActiveDeploymentWithASuperset() throws Exception {
		CENTRAL.reset();
		CENTRAL.POST("/api/v1/publisher/upload", request -> new Response(201, "central-supersede", java.util.Map.of()))
			.POST("/api/v1/publisher/status", request -> Response.json(deploymentStatus("PENDING")));

		String older = upload(bundle("com/example/supersede-a/1.0.0/supersede-a-1.0.0.pom",
				"com/example/supersede-b/1.0.0/supersede-b-1.0.0.pom"));
		upload(bundle("com/example/supersede-a/1.0.0/supersede-a-1.0.0.pom",
				"com/example/supersede-b/1.0.0/supersede-b-1.0.0.pom",
				"com/example/supersede-c/1.0.0/supersede-c-1.0.0.pom"));

		awaitState(older, "FAILED");
		this.mockMvc.perform(post("/api/v1/publisher/status").param("id", older).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.errors.superseded[0]").exists());
	}

	@Test
	void uploadRejectsAMalformedBundle() throws Exception {
		this.mockMvc.perform(uploadRequest("not a zip".getBytes(StandardCharsets.UTF_8)))
			.andExpect(status().isBadRequest());
	}

	@Test
	void uploadRejectsACoordinateOutsideTheAllowedNamespaces() throws Exception {
		this.mockMvc.perform(uploadRequest(bundle("org/other/demo/1.0.0/demo-1.0.0.pom")))
			.andExpect(status().isForbidden());
	}

	@Test
	void statusCallsAreRetriedUpToTheLimit() throws Exception {
		CENTRAL.reset();
		AtomicInteger statusCalls = new AtomicInteger();
		CENTRAL.POST("/api/v1/publisher/upload", request -> new Response(201, "central-limit", java.util.Map.of()))
			.POST("/api/v1/publisher/status", request -> {
				statusCalls.incrementAndGet();
				return new Response(503, "unavailable", java.util.Map.of());
			});

		String jobId = upload(bundle("com/example/limit/1.0.0/limit-1.0.0.pom"));
		awaitState(jobId, "FAILED");
		assertThat(statusCalls).hasValueGreaterThanOrEqualTo(5);
	}

	private String upload(byte[] bundle) throws Exception {
		MvcResult result = this.mockMvc.perform(uploadRequest(bundle)).andExpect(status().isCreated()).andReturn();
		String jobId = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(jobId).isNotBlank();
		return jobId;
	}

	private MockMultipartHttpServletRequestBuilder uploadRequest(byte[] bundle) {
		MockMultipartFile file = new MockMultipartFile("bundle", "central-bundle.zip", "application/zip", bundle);
		return multipart("/api/v1/publisher/upload").file(file)
			.param("name", "Deployment")
			.param("publishingType", "AUTOMATIC")
			.with(csrf());
	}

	private void awaitState(String jobId, String state) {
		await().pollInSameThread()
			.atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> this.mockMvc.perform(post("/api/v1/publisher/status").param("id", jobId).with(csrf()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deploymentState").value(state)));
	}

	private static String deploymentStatus(String state) {
		return """
				{"deploymentId":"central-deployment","deploymentName":"Deployment","deploymentState":"%s",
				 "purls":["pkg:maven/com.example/demo@1.0.0"],"errors":{},"warnings":[]}
				""".formatted(state);
	}

	private static byte[] bundle(String entry) throws IOException {
		return bundleWithContent(entry, "<project/>");
	}

	private static byte[] bundleWithContent(String entry, String content) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry(entry));
			zip.write(content.getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		return bytes.toByteArray();
	}

	private static byte[] bundle(String... entries) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			for (String entry : entries) {
				zip.putNextEntry(new ZipEntry(entry));
				zip.write("<project/>".getBytes(StandardCharsets.UTF_8));
				zip.closeEntry();
			}
		}
		return bytes.toByteArray();
	}

}
