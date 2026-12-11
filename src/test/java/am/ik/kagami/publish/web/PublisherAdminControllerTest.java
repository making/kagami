package am.ik.kagami.publish.web;

import am.ik.kagami.publish.Gav;
import am.ik.kagami.publish.PublishJob;
import am.ik.kagami.publish.PublishJobStore;
import am.ik.kagami.publish.PublishState;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests for the read-only publisher status page and its htmx fragment.
 */
@SpringBootTest(properties = { "kagami.publish.targets.central.base-url=http://127.0.0.1:9",
		"kagami.publish.targets.central.username=test-user", "kagami.publish.targets.central.token=test-token",
		"kagami.publish.targets.central.allowed-namespaces=com.example", "spring.security.user.name=test-user",
		"spring.security.user.password=test-password" })
@AutoConfigureMockMvc
@WithMockUser(username = "test-user", authorities = "artifacts:admin")
class PublisherAdminControllerTest {

	private static final String QUEUED_ID = "11111111-1111-1111-1111-111111111111";

	private static final String PUBLISHED_ID = "22222222-2222-2222-2222-222222222222";

	private static final String FAILED_ID = "33333333-3333-3333-3333-333333333333";

	@TempDir
	static Path tempDir;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	PublishJobStore store;

	@DynamicPropertySource
	static void configureProperties(DynamicPropertyRegistry registry) {
		registry.add("kagami.storage.path", () -> tempDir.toString());
	}

	@BeforeEach
	void clearJobs() {
		this.store.findAll().forEach(job -> this.store.remove(job.id()));
	}

	@Test
	void adminPageShowsThePublisherStatusAndJobs() throws Exception {
		seedJobs();

		this.mockMvc.perform(get("/admin/publisher"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Publisher Status")))
			.andExpect(content().string(containsString("hx-get=\"/app/admin/publisher\"")))
			.andExpect(content().string(containsString("hx-trigger=\"load, every 5s\"")))
			.andExpect(content().string(containsString(">Refresh</button>")))
			.andExpect(content().string(containsString("href=\"/admin\"")))
			.andExpect(content().string(containsString("Receives uploads")))
			.andExpect(content().string(containsString("central")))
			.andExpect(content().string(containsString("Queue depth")))
			.andExpect(content().string(containsString("Oldest queued job")))
			.andExpect(content().string(containsString("SNAPSHOT Passthrough")))
			.andExpect(content().string(containsString("Accepted uploads")))
			.andExpect(content().string(containsString("11111111")))
			.andExpect(content().string(containsString("QUEUED")))
			.andExpect(content().string(containsString("PUBLISHED")))
			.andExpect(content().string(containsString("FAILED")))
			.andExpect(content().string(containsString("com.example:queued:1.0.0")))
			.andExpect(content().string(containsString("Upstream validation failed; error: bad pom")));
	}

	@Test
	void fragmentRendersWithoutThePageLayout() throws Exception {
		seedJobs();

		this.mockMvc.perform(get("/app/admin/publisher"))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString("<!DOCTYPE html>"))))
			.andExpect(content().string(containsString("Publish Jobs")))
			.andExpect(content().string(containsString("Upstream validation failed; error: bad pom")));
	}

	@Test
	void fragmentShowsTheEmptyStateWithoutJobs() throws Exception {
		this.mockMvc.perform(get("/app/admin/publisher"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("No publish jobs.")));
	}

	@Test
	@WithMockUser(username = "test-user", authorities = "artifacts:read")
	void nonAdminCannotOpenThePublisherPage() throws Exception {
		this.mockMvc.perform(get("/admin/publisher")).andExpect(status().isForbidden());
	}

	private void seedJobs() {
		Instant now = Instant.now();
		save(QUEUED_ID, 1, PublishState.QUEUED, "queued", null, now.minus(Duration.ofMinutes(2)));
		save(PUBLISHED_ID, 2, PublishState.PUBLISHED, "published", null, now.minus(Duration.ofMinutes(1)));
		save(FAILED_ID, 3, PublishState.FAILED, "failed", "Upstream validation failed; error: bad pom", now);
	}

	private void save(String id, long sequence, PublishState state, String artifact, @Nullable String lastError,
			Instant updatedAt) {
		Gav gav = Gav.builder().groupId("com.example").artifactId(artifact).version("1.0.0").build();
		this.store.save(PublishJob.builder()
			.id(id)
			.sequence(sequence)
			.state(state)
			.bundleSha256("sha-" + id)
			.gavs(Set.of(gav))
			.targetId("central")
			.name("Deployment")
			.publishingType("AUTOMATIC")
			.attempts(state == PublishState.FAILED ? 3 : 0)
			.lastError(lastError)
			.createdAt(updatedAt)
			.updatedAt(updatedAt)
			.build());
	}

}
