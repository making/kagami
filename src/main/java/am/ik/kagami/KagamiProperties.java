package am.ik.kagami;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import am.ik.kagami.rbac.RbacBuiltins;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.io.ApplicationResourceLoader;
import org.springframework.boot.ssl.pem.PemContent;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.util.StreamUtils;
import org.springframework.util.unit.DataSize;

/**
 * Configuration properties for Kagami mirror server
 */
@ConfigurationProperties(prefix = "kagami")
public record KagamiProperties(@DefaultValue Storage storage, @DefaultValue Map<String, Repository> repositories,
		@Nullable Proxy proxy, @DefaultValue Jwt jwt, @DefaultValue Authentication authentication,
		@DefaultValue Rbac rbac, @DefaultValue SigstoreConfig sigstore, @DefaultValue UpstreamConfig upstream,
		@DefaultValue MetadataCacheConfig metadataCache, @DefaultValue Publish publish,
		@DefaultValue TokenConfig token) {

	public static Builder builder() {
		return new Builder();
	}

	public static final class Builder {

		@Nullable private Storage storage;

		@Nullable private Map<String, Repository> repositories;

		@Nullable private Proxy proxy;

		@Nullable private Jwt jwt;

		@Nullable private Authentication authentication;

		@Nullable private Rbac rbac;

		@Nullable private SigstoreConfig sigstore;

		@Nullable private UpstreamConfig upstream;

		@Nullable private MetadataCacheConfig metadataCache;

		@Nullable private Publish publish;

		@Nullable private TokenConfig token;

		private Builder() {
		}

		public Builder token(TokenConfig token) {
			this.token = token;
			return this;
		}

		public Builder publish(@Nullable Publish publish) {
			this.publish = publish;
			return this;
		}

		public Builder upstream(@Nullable UpstreamConfig upstream) {
			this.upstream = upstream;
			return this;
		}

		public Builder metadataCache(@Nullable MetadataCacheConfig metadataCache) {
			this.metadataCache = metadataCache;
			return this;
		}

		public Builder storage(Storage storage) {
			this.storage = storage;
			return this;
		}

		public Builder repositories(Map<String, Repository> repositories) {
			this.repositories = repositories;
			return this;
		}

		public Builder proxy(@Nullable Proxy proxy) {
			this.proxy = proxy;
			return this;
		}

		public Builder jwt(Jwt jwt) {
			this.jwt = jwt;
			return this;
		}

		public Builder authentication(Authentication authentication) {
			this.authentication = authentication;
			return this;
		}

		public Builder rbac(Rbac rbac) {
			this.rbac = rbac;
			return this;
		}

		public Builder sigstore(@Nullable SigstoreConfig sigstore) {
			this.sigstore = sigstore;
			return this;
		}

		public KagamiProperties build() {
			return new KagamiProperties(Objects.requireNonNull(this.storage, "storage is required"),
					Objects.requireNonNull(this.repositories, "repositories is required"), this.proxy,
					Objects.requireNonNull(this.jwt, "jwt is required"),
					Objects.requireNonNull(this.authentication, "authentication is required"),
					this.rbac == null ? Rbac.builder().build() : this.rbac,
					Objects.requireNonNullElse(this.sigstore,
							new SigstoreConfig("cosign", Duration.ofSeconds(60), 2, Duration.ofSeconds(5))),
					Objects.requireNonNullElseGet(this.upstream,
							() -> new UpstreamConfig(Duration.ofSeconds(5), Duration.ofSeconds(30), 5,
									Duration.ofSeconds(30), List.of())),
					Objects.requireNonNullElseGet(this.metadataCache,
							() -> new MetadataCacheConfig(Duration.ofMinutes(5), Duration.ofHours(1), 256,
									DataSize.ofMegabytes(10))),
					Objects.requireNonNullElseGet(this.publish, Publish::disabled),
					Objects.requireNonNullElseGet(this.token, () -> new TokenConfig(Duration.ofDays(3650))));
		}

	}

	/**
	 * Storage backend settings.
	 *
	 * @param type the backend that holds the mirrored artifacts
	 * @param path the base directory of the {@link StorageType#LOCAL} backend
	 * @param s3 the {@link StorageType#S3} backend settings, required when {@code type}
	 * is {@code S3}
	 */
	public record Storage(@DefaultValue("local") StorageType type, @Nullable String path, @Nullable S3 s3) {

		public static Builder builder() {
			return new Builder();
		}

		/**
		 * Amazon S3 or S3-compatible object storage settings. Endpoint, region and
		 * credentials are configured through {@code spring.cloud.aws.*}.
		 *
		 * @param bucket the bucket that holds the mirrored artifacts
		 * @param keyPrefix optional prefix prepended to every object key, in front of the
		 * repository id
		 */
		public record S3(String bucket, @Nullable String keyPrefix) {
		}

		public static final class Builder {

			private StorageType type = StorageType.LOCAL;

			@Nullable private String path;

			@Nullable private S3 s3;

			private Builder() {
			}

			public Builder type(StorageType type) {
				this.type = type;
				return this;
			}

			public Builder path(@Nullable String path) {
				this.path = path;
				return this;
			}

			public Builder s3(@Nullable S3 s3) {
				this.s3 = s3;
				return this;
			}

			public Storage build() {
				return new Storage(this.type, this.path, this.s3);
			}

		}

	}

	public enum StorageType {

		LOCAL, S3

	}

	/**
	 * A remote repository mirrored by Kagami.
	 *
	 * @param url the base URL of the remote repository
	 * @param username optional user name for Basic authentication against the remote
	 * repository
	 * @param password optional password for Basic authentication against the remote
	 * repository
	 * @param isPrivate whether the repository requires authentication to access
	 * @param priority the display priority; repositories with a higher priority are
	 * listed first on the web UI and in the generated configuration examples. Defaults to
	 * {@code 0}
	 * @param sigstore the sigstore attestation bundle settings
	 * @param format the repository format, one of {@code maven}, {@code npm} or
	 * {@code pypi}; defaults to {@code maven}
	 * @param allowedHosts the hosts an index may link to for artifact downloads; empty
	 * means the format's default hosts (for PyPI, the repository host together with
	 * {@code pypi.org} and {@code files.pythonhosted.org})
	 * @param token optional bearer token sent to the remote repository instead of Basic
	 * authentication; used by registries such as Artifactory and GitHub Packages that
	 * authenticate with a token
	 * @param retention optional artifact retention policy; when neither limit is set,
	 * mirrored artifacts are kept forever
	 */
	public record Repository(String url, @Nullable String username, @Nullable String password,
			@DefaultValue("false") boolean isPrivate, @DefaultValue("0") int priority, @DefaultValue Sigstore sigstore,
			@DefaultValue("maven") String format, @DefaultValue List<String> allowedHosts, @Nullable String token,
			@DefaultValue Retention retention) implements Comparable<Repository> {

		/**
		 * The natural ordering sorts by priority, higher first, so that a plain
		 * {@code sorted()} call lists repositories in display order.
		 */
		@Override
		public int compareTo(Repository other) {
			return Integer.compare(other.priority, this.priority);
		}

		public static Builder builder() {
			return new Builder();
		}

		public static final class Builder {

			@Nullable private String url;

			@Nullable private String username;

			@Nullable private String password;

			private boolean isPrivate;

			private int priority;

			@Nullable private Sigstore sigstore;

			private String format = "maven";

			private List<String> allowedHosts = List.of();

			@Nullable private String token;

			@Nullable private Retention retention;

			private Builder() {
			}

			public Builder retention(@Nullable Retention retention) {
				this.retention = retention;
				return this;
			}

			public Builder allowedHosts(List<String> allowedHosts) {
				this.allowedHosts = allowedHosts;
				return this;
			}

			public Builder url(String url) {
				this.url = url;
				return this;
			}

			public Builder username(@Nullable String username) {
				this.username = username;
				return this;
			}

			public Builder password(@Nullable String password) {
				this.password = password;
				return this;
			}

			public Builder isPrivate(boolean isPrivate) {
				this.isPrivate = isPrivate;
				return this;
			}

			public Builder priority(int priority) {
				this.priority = priority;
				return this;
			}

			public Builder format(String format) {
				this.format = format;
				return this;
			}

			public Builder token(@Nullable String token) {
				this.token = token;
				return this;
			}

			public Repository build() {
				return new Repository(Objects.requireNonNull(this.url, "url is required"), this.username, this.password,
						this.isPrivate, this.priority,
						this.sigstore == null ? Sigstore.builder().build() : this.sigstore,
						Objects.requireNonNull(this.format, "format is required"),
						this.allowedHosts == null ? List.of() : List.copyOf(this.allowedHosts), this.token,
						this.retention == null ? Retention.builder().build() : this.retention);
			}

			public Builder sigstore(@Nullable Sigstore sigstore) {
				this.sigstore = sigstore;
				return this;
			}

		}

	}

	/**
	 * Artifact retention policy of a repository. Both limits are optional; when neither
	 * is set, mirrored artifacts are kept forever.
	 * <p>
	 * The policy applies to the artifact storage only. The mutable index cache is bounded
	 * separately by {@link MetadataCacheConfig}.
	 *
	 * @param maxSize the maximum total size of the repository in artifact storage; when
	 * exceeded, the oldest artifacts are evicted first
	 * @param maxAge the maximum age of an artifact; an artifact whose newest file is
	 * older is evicted
	 */
	public record Retention(@Nullable DataSize maxSize, @Nullable Duration maxAge) {

		public Retention {
			if (maxSize != null && maxSize.toBytes() < 1) {
				throw new IllegalArgumentException("maxSize must be positive");
			}
			if (maxAge != null && maxAge.isNegative()) {
				throw new IllegalArgumentException("maxAge must not be negative");
			}
		}

		/**
		 * Whether the policy removes anything. A policy with neither limit keeps every
		 * artifact.
		 * @return {@code true} if at least one limit is set
		 */
		public boolean enabled() {
			return this.maxSize != null || this.maxAge != null;
		}

		public static Builder builder() {
			return new Builder();
		}

		public static final class Builder {

			@Nullable private DataSize maxSize;

			@Nullable private Duration maxAge;

			private Builder() {
			}

			public Builder maxSize(@Nullable DataSize maxSize) {
				this.maxSize = maxSize;
				return this;
			}

			public Builder maxAge(@Nullable Duration maxAge) {
				this.maxAge = maxAge;
				return this;
			}

			public Retention build() {
				return new Retention(this.maxSize, this.maxAge);
			}

		}

	}

	/**
	 * Sigstore bundle verification settings that apply to the whole application.
	 *
	 * @param cosignPath the path of the cosign binary used to verify bundles; defaults to
	 * {@code cosign}, relying on the {@code PATH} environment variable
	 * @param timeout the timeout of a single cosign invocation; defaults to 60 seconds
	 * @param maxConcurrentVerifications the maximum number of cosign processes that run
	 * at the same time; defaults to 2
	 * @param maxWait how long a request waits for a verification slot before it is
	 * rejected; defaults to 5 seconds
	 */
	public record SigstoreConfig(@DefaultValue("cosign") String cosignPath, @DefaultValue("60s") Duration timeout,
			@DefaultValue("2") int maxConcurrentVerifications, @DefaultValue("5s") Duration maxWait) {

		public SigstoreConfig {
			Objects.requireNonNull(cosignPath, "cosignPath is required");
			Objects.requireNonNull(timeout, "timeout is required");
			Objects.requireNonNull(maxWait, "maxWait is required");
			if (maxConcurrentVerifications < 1) {
				throw new IllegalArgumentException("maxConcurrentVerifications must be at least 1");
			}
			if (maxWait.isNegative()) {
				throw new IllegalArgumentException("maxWait must not be negative");
			}
		}
	}

	/**
	 * Outbound fetch settings for the configured upstream repositories.
	 *
	 * @param connectTimeout the connect timeout of an outbound fetch; defaults to 5
	 * seconds
	 * @param requestTimeout the read timeout of an outbound fetch; defaults to 30 seconds
	 * @param failureThreshold how many consecutive failures open the circuit; defaults to
	 * 5
	 * @param openDuration how long the circuit stays open; defaults to 30 seconds
	 * @param tarballHosts the hosts an npm tarball URL from a packument may point at,
	 * besides the host of the repository URL. An npm packument contains absolute
	 * {@code dist.tarball} URLs, which are fetched from the upstream; the allowlist stops
	 * a compromised or misconfigured registry from sending Kagami to an arbitrary host.
	 * When empty, only the host of the repository URL is allowed
	 */
	public record UpstreamConfig(@DefaultValue("5s") Duration connectTimeout,
			@DefaultValue("30s") Duration requestTimeout, @DefaultValue("5") int failureThreshold,
			@DefaultValue("30s") Duration openDuration, @DefaultValue List<String> tarballHosts) {

		public UpstreamConfig {
			Objects.requireNonNull(connectTimeout, "connectTimeout is required");
			Objects.requireNonNull(requestTimeout, "requestTimeout is required");
			Objects.requireNonNull(openDuration, "openDuration is required");
			if (failureThreshold < 1) {
				throw new IllegalArgumentException("failureThreshold must be at least 1");
			}
			tarballHosts = List.copyOf(tarballHosts == null ? List.of() : tarballHosts);
		}
	}

	/**
	 * Settings of the in-memory cache that holds mutable upstream indexes such as
	 * {@code maven-metadata.xml}, npm packuments and PyPI simple indexes.
	 * <p>
	 * Index documents are kept in memory instead of artifact storage: they have absolute
	 * upstream URLs and a Content-Type that the artifact storage cannot preserve, and
	 * they would pollute the browse listing. Every Kagami instance revalidates after
	 * {@code ttl}; the cache is not shared between replicas.
	 *
	 * @param ttl how long a cached index is served without asking the upstream again;
	 * defaults to 5 minutes
	 * @param staleTtl how long a stale index may be served while the upstream fails,
	 * after {@code ttl} has elapsed; defaults to 1 hour
	 * @param maxEntries the maximum number of cached indexes; the least recently used
	 * entry is evicted first; defaults to 256
	 * @param maxBodySize the maximum size of an upstream index body; a larger body is
	 * rejected instead of being read into memory; defaults to 10MB
	 */
	public record MetadataCacheConfig(@DefaultValue("5m") Duration ttl, @DefaultValue("1h") Duration staleTtl,
			@DefaultValue("256") int maxEntries, @DefaultValue("10MB") DataSize maxBodySize) {

		public MetadataCacheConfig {
			Objects.requireNonNull(ttl, "ttl is required");
			Objects.requireNonNull(staleTtl, "staleTtl is required");
			Objects.requireNonNull(maxBodySize, "maxBodySize is required");
			if (ttl.isNegative()) {
				throw new IllegalArgumentException("ttl must not be negative");
			}
			if (staleTtl.isNegative()) {
				throw new IllegalArgumentException("staleTtl must not be negative");
			}
			if (maxEntries < 1) {
				throw new IllegalArgumentException("maxEntries must be at least 1");
			}
			if (maxBodySize.toBytes() < 1) {
				throw new IllegalArgumentException("maxBodySize must be positive");
			}
		}
	}

	/**
	 * The trust anchor of the bundle verification: a pinned public key or the keyless
	 * Fulcio certificate embedded in the bundle.
	 */
	public enum Verification {

		/** Verify the bundle against the pinned public key ({@code publicKeyUrl}). */
		KEY,

		/**
		 * Verify the bundle's embedded certificate against identity and OIDC issuer
		 * constraints, with full transparency log verification.
		 */
		KEYLESS

	}

	/**
	 * Sigstore attestation bundle settings for a repository.
	 *
	 * @param enabled whether Kagami fetches sigstore attestation bundles distributed by
	 * the upstream repository as sidecar files of artifacts; defaults to {@code false}
	 * @param bundleSuffixes the suffixes of bundle files tried as
	 * {@code <artifact filename> + "." + suffix} against the upstream; defaults to
	 * {@code attestation.sigstore.json} (Tanzu Spring) and {@code sigstore.json} (Maven
	 * Central)
	 * @param publicKeyUrl the URL of the public key used to verify the bundles; used by
	 * {@link Verification#KEY} bundle verification, not by proxying
	 * @param verification the trust anchor used by bundle verification; defaults to
	 * {@link Verification#KEY}
	 * @param attestationType the attestation type passed to
	 * {@code cosign verify-blob-attestation}; defaults to {@code slsaprovenance1}
	 * @param certificateIdentityRegExp the OIDC identity regexp the certificate embedded
	 * in a keyless bundle must match ({@code --certificate-identity-regexp})
	 * @param certificateOidcIssuer the OIDC issuer the certificate embedded in a keyless
	 * bundle must carry ({@code --certificate-oidc-issuer})
	 */
	public record Sigstore(@DefaultValue("false") boolean enabled, @Nullable List<String> bundleSuffixes,
			@Nullable String publicKeyUrl, @DefaultValue("KEY") Verification verification,
			@DefaultValue("slsaprovenance1") String attestationType, @Nullable String certificateIdentityRegExp,
			@Nullable String certificateOidcIssuer) {

		public static final List<String> DEFAULT_BUNDLE_SUFFIXES = List.of("attestation.sigstore.json",
				"sigstore.json");

		public Sigstore {
			if (bundleSuffixes == null || bundleSuffixes.isEmpty()) {
				bundleSuffixes = DEFAULT_BUNDLE_SUFFIXES;
			}
			bundleSuffixes = List.copyOf(bundleSuffixes);
			verification = verification == null ? Verification.KEY : verification;
			if (attestationType == null || attestationType.isEmpty()) {
				attestationType = "slsaprovenance1";
			}
		}

		public static Builder builder() {
			return new Builder();
		}

		public static final class Builder {

			private boolean enabled;

			@Nullable private List<String> bundleSuffixes;

			@Nullable private String publicKeyUrl;

			@Nullable private Verification verification;

			@Nullable private String attestationType;

			@Nullable private String certificateIdentityRegExp;

			@Nullable private String certificateOidcIssuer;

			private Builder() {
			}

			public Builder enabled(boolean enabled) {
				this.enabled = enabled;
				return this;
			}

			public Builder bundleSuffixes(@Nullable List<String> bundleSuffixes) {
				this.bundleSuffixes = bundleSuffixes;
				return this;
			}

			public Builder publicKeyUrl(@Nullable String publicKeyUrl) {
				this.publicKeyUrl = publicKeyUrl;
				return this;
			}

			public Builder verification(@Nullable Verification verification) {
				this.verification = verification;
				return this;
			}

			public Builder attestationType(@Nullable String attestationType) {
				this.attestationType = attestationType;
				return this;
			}

			public Builder certificateIdentityRegExp(@Nullable String certificateIdentityRegExp) {
				this.certificateIdentityRegExp = certificateIdentityRegExp;
				return this;
			}

			public Builder certificateOidcIssuer(@Nullable String certificateOidcIssuer) {
				this.certificateOidcIssuer = certificateOidcIssuer;
				return this;
			}

			public Sigstore build() {
				return new Sigstore(this.enabled, this.bundleSuffixes, this.publicKeyUrl,
						Objects.requireNonNullElse(this.verification, Verification.KEY),
						Objects.requireNonNullElse(this.attestationType, "slsaprovenance1"),
						this.certificateIdentityRegExp, this.certificateOidcIssuer);
			}

		}

	}

	/**
	 * HTTP proxy settings for outgoing connections to remote repositories.
	 *
	 * @param url proxy used for {@code http} repositories and, unless {@code httpsUrl} is
	 * set, for {@code https} repositories as well
	 * @param httpsUrl proxy used for {@code https} repositories
	 * @param username user name for proxy authentication, unless the credentials are
	 * embedded in the proxy URL
	 * @param password password for proxy authentication, unless the credentials are
	 * embedded in the proxy URL
	 * @param nonProxyHosts hosts that must be reached without going through the proxy
	 */
	public record Proxy(@Nullable String url, @Nullable String httpsUrl, @Nullable String username,
			@Nullable String password, @DefaultValue List<String> nonProxyHosts) {

		public static Builder builder() {
			return new Builder();
		}

		public static final class Builder {

			@Nullable private String url;

			@Nullable private String httpsUrl;

			@Nullable private String username;

			@Nullable private String password;

			private List<String> nonProxyHosts = List.of();

			private Builder() {
			}

			public Builder url(@Nullable String url) {
				this.url = url;
				return this;
			}

			public Builder httpsUrl(@Nullable String httpsUrl) {
				this.httpsUrl = httpsUrl;
				return this;
			}

			public Builder username(@Nullable String username) {
				this.username = username;
				return this;
			}

			public Builder password(@Nullable String password) {
				this.password = password;
				return this;
			}

			public Builder nonProxyHosts(List<String> nonProxyHosts) {
				this.nonProxyHosts = nonProxyHosts;
				return this;
			}

			public Proxy build() {
				return new Proxy(this.url, this.httpsUrl, this.username, this.password, this.nonProxyHosts);
			}

		}

	}

	/**
	 * Token issuance settings.
	 *
	 * @param maxValidity the longest token validity accepted; defaults to {@code 3650d}
	 * (10 years). JWT tokens cannot be revoked, so a deployment that wants a stricter
	 * upper bound should configure it here
	 */
	public record TokenConfig(@DefaultValue("3650d") Duration maxValidity) {

		public TokenConfig {
			Objects.requireNonNull(maxValidity, "maxValidity is required");
			if (maxValidity.isZero() || maxValidity.isNegative()) {
				throw new IllegalArgumentException("maxValidity must be positive");
			}
		}

	}

	public static class Jwt {

		/**
		 * The private key bundled with Kagami. Tokens signed with it are not secure
		 * because the key pair ships with the application.
		 */
		public static final String DEFAULT_PRIVATE_KEY = "classpath:kagami-private.pem";

		/** The public key bundled with Kagami. */
		public static final String DEFAULT_PUBLIC_KEY = "classpath:kagami-public.pem";

		private final @Nullable String publicKeyLocation;

		private final @Nullable String privateKeyLocation;

		private final @Nullable RSAPublicKey publicKey;

		private final @Nullable RSAPrivateKey privateKey;

		// to support `base64:` prefix
		private static final ResourceLoader resourceLoader = ApplicationResourceLoader.get();

		public Jwt(@Nullable String publicKey, @Nullable String privateKey) {
			this.publicKeyLocation = publicKey;
			this.privateKeyLocation = privateKey;
			this.publicKey = publicKey == null ? null : resourceToPublicKey(resourceLoader.getResource(publicKey));
			this.privateKey = privateKey == null ? null : resourceToPrivateKey(resourceLoader.getResource(privateKey));
		}

		/**
		 * Whether the built-in (bundled) PEM keys are in use. {@code true} when either
		 * key location still points at the bundled key pair.
		 */
		public boolean defaultKeys() {
			return DEFAULT_PUBLIC_KEY.equals(this.publicKeyLocation)
					|| DEFAULT_PRIVATE_KEY.equals(this.privateKeyLocation);
		}

		public RSAPublicKey publicKey() {
			return Objects.requireNonNull(this.publicKey, "'kagami.jwt.public-key' is not configured");
		}

		public RSAPrivateKey privateKey() {
			return Objects.requireNonNull(this.privateKey, "'kagami.jwt.private-key' is not configured");
		}

		public String keyId() {
			byte[] publicKeyDERBytes = publicKey().getEncoded();
			try {
				MessageDigest hasher = MessageDigest.getInstance("SHA-256");
				byte[] publicKeyDERHash = hasher.digest(publicKeyDERBytes);
				return Base64.getUrlEncoder().withoutPadding().encodeToString(publicKeyDERHash);
			}
			catch (NoSuchAlgorithmException e) {
				throw new RuntimeException(e);
			}
		}

		static RSAPublicKey resourceToPublicKey(Resource resource) {
			try (InputStream stream = resource.getInputStream()) {
				byte[] content = Base64.getDecoder()
					.decode(StreamUtils.copyToString(stream, StandardCharsets.UTF_8)
						.replace("-----BEGIN PUBLIC KEY-----", "")
						.replace("-----END PUBLIC KEY-----", "")
						.replace("\n", ""));
				X509EncodedKeySpec spec = new X509EncodedKeySpec(content);
				return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
			}
			catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			catch (InvalidKeySpecException | NoSuchAlgorithmException e) {
				throw new RuntimeException(e);
			}
		}

		static RSAPrivateKey resourceToPrivateKey(Resource resource) {
			try (InputStream stream = resource.getInputStream()) {
				PemContent pemContent = Objects.requireNonNull(
						PemContent.of(StreamUtils.copyToString(stream, StandardCharsets.UTF_8)),
						"No PEM content found in " + resource);
				return (RSAPrivateKey) Objects.requireNonNull(pemContent.getPrivateKey(),
						"No private key found in " + resource);
			}
			catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}

	}

	public record Authentication(@DefaultValue("simple") AuthenticationType type,
			@DefaultValue(".*") List<Pattern> allowedNamePatterns) {
	}

	public enum AuthenticationType {

		SIMPLE, OIDC

	}

	/**
	 * Group-based RBAC settings. A group is a named set of authorities and users are
	 * mapped to groups through properties; a group never appears in authorization rules
	 * itself, only the authorities it expands into do. The authority vocabulary reuses
	 * the JWT scope vocabulary ({@code artifacts:read}, {@code artifacts:delete},
	 * {@code artifacts:admin}), so scope-based and group-based authorization share one
	 * namespace.
	 * <p>
	 * Group names containing {@code @} or {@code .} must be configured with the bracket
	 * notation (e.g. {@code kagami.rbac.mappings.users[taro@example.com]=editors}) so
	 * that Spring Boot relaxed binding does not mangle the key.
	 *
	 * @param defaultGroup the group applied to users absent from every mapping
	 * @param groups the group definitions: group name to the authorities it expands into;
	 * merged over the built-in groups ({@code administrators}, {@code editors},
	 * {@code viewers}) so that an entry with the same name overrides the built-in one
	 * @param mappings the user to groups and IdP groups claim to groups mappings
	 * @param groupsClaim the name of the OIDC claim that carries the IdP group
	 * memberships, bound from {@code kagami.rbac.groups-claim}; defaults to
	 * {@code groups}
	 */
	public record Rbac(@DefaultValue(RbacBuiltins.DEFAULT_GROUP) String defaultGroup,
			@DefaultValue Map<String, List<String>> groups, @DefaultValue Mappings mappings,
			@DefaultValue(RbacBuiltins.DEFAULT_GROUPS_CLAIM) String groupsClaim) {

		public static Builder builder() {
			return new Builder();
		}

		public Rbac {
			Map<String, List<String>> merged = new LinkedHashMap<>(RbacBuiltins.BUILT_IN_GROUPS);
			merged.putAll(groups == null ? Map.of() : groups);
			groups = Map.copyOf(merged);
			mappings = mappings == null ? new Mappings(Map.of(), Map.of()) : mappings;
			groupsClaim = groupsClaim == null ? RbacBuiltins.DEFAULT_GROUPS_CLAIM : groupsClaim;
		}

		public static final class Builder {

			private String defaultGroup = RbacBuiltins.DEFAULT_GROUP;

			private Map<String, List<String>> groups = Map.of();

			private Mappings mappings = new Mappings(Map.of(), Map.of());

			private String groupsClaim = RbacBuiltins.DEFAULT_GROUPS_CLAIM;

			private Builder() {
			}

			public Builder defaultGroup(String defaultGroup) {
				this.defaultGroup = defaultGroup;
				return this;
			}

			public Builder groups(Map<String, List<String>> groups) {
				this.groups = groups;
				return this;
			}

			public Builder mappings(Mappings mappings) {
				this.mappings = mappings;
				return this;
			}

			public Builder groupsClaim(String groupsClaim) {
				this.groupsClaim = groupsClaim;
				return this;
			}

			public Rbac build() {
				return new Rbac(this.defaultGroup, this.groups, this.mappings, this.groupsClaim);
			}

		}

	}

	/**
	 * The user to groups and IdP groups claim to groups mappings.
	 *
	 * @param users the username to groups mapping, common to simple and OIDC
	 * authentication, bound from {@code kagami.rbac.mappings.users.*}
	 * @param groups the IdP groups claim value to Kagami groups translation for OIDC
	 * authentication, bound from {@code kagami.rbac.mappings.groups.*}
	 */
	public record Mappings(@DefaultValue Map<String, List<String>> users,
			@DefaultValue Map<String, List<String>> groups) {
	}

	/**
	 * Settings of the transparent publisher proxy that forwards deployments to an
	 * upstream registry such as the Sonatype Central Portal.
	 *
	 * @param targets the publish targets by id; the first entry receives every upload
	 * because the client protocol has no target selector. An empty map disables the
	 * publisher endpoints
	 * @param pollInterval how often the upstream deployment status is polled; defaults to
	 * 5 seconds
	 * @param cleanupInterval how often completed bundles and failed jobs past their
	 * retention are purged; defaults to 1 hour
	 */
	public record Publish(@DefaultValue Map<String, PublishTarget> targets, @DefaultValue("5s") Duration pollInterval,
			@DefaultValue("1h") Duration cleanupInterval) {

		public Publish {
			targets = targets == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(targets));
			Objects.requireNonNull(pollInterval, "pollInterval is required");
			Objects.requireNonNull(cleanupInterval, "cleanupInterval is required");
			if (pollInterval.isNegative() || pollInterval.isZero()) {
				throw new IllegalArgumentException("pollInterval must be positive");
			}
			if (cleanupInterval.isNegative() || cleanupInterval.isZero()) {
				throw new IllegalArgumentException("cleanupInterval must be positive");
			}
		}

		/**
		 * A disabled publisher configuration.
		 * @return the configuration with no target
		 */
		public static Publish disabled() {
			return new Publish(Map.of(), Duration.ofSeconds(5), Duration.ofHours(1));
		}

		/**
		 * Whether at least one publish target is configured.
		 * @return {@code true} if the publisher endpoints are available
		 */
		public boolean enabled() {
			return !this.targets.isEmpty();
		}

	}

	/**
	 * A single upstream publishing target.
	 *
	 * @param baseUrl the upstream base URL, e.g. {@code https://central.sonatype.com}
	 * @param username the upstream user name
	 * @param token the upstream user token
	 * @param snapshotsUrl the upstream SNAPSHOT repository URL that receives {@code PUT}
	 * requests outside the bundle flow; defaults to
	 * {@code https://central.sonatype.com/repository/maven-snapshots/}
	 * @param allowedNamespaces the group ID prefixes this target accepts; an empty list
	 * accepts every namespace
	 * @param rate the outbound rate limit
	 * @param retry the retry policy for {@code 429} and {@code 503}
	 * @param autoPublish whether a validated deployment is published automatically;
	 * defaults to {@code true}
	 * @param supersede the supersede mode; only {@code superset-only} is supported
	 * @param retention the retention policy of temporary bundles
	 */
	public record PublishTarget(String baseUrl, String username, String token,
			@DefaultValue("https://central.sonatype.com/repository/maven-snapshots/") String snapshotsUrl,
			@DefaultValue List<String> allowedNamespaces, @DefaultValue PublishRate rate,
			@DefaultValue PublishRetry retry, @DefaultValue("true") boolean autoPublish,
			@DefaultValue("superset-only") String supersede, @DefaultValue PublishRetention retention) {

		public PublishTarget {
			Objects.requireNonNull(baseUrl, "baseUrl is required");
			Objects.requireNonNull(username, "username is required");
			Objects.requireNonNull(token, "token is required");
			Objects.requireNonNull(snapshotsUrl, "snapshotsUrl is required");
			allowedNamespaces = allowedNamespaces == null ? List.of() : List.copyOf(allowedNamespaces);
			Objects.requireNonNull(rate, "rate is required");
			Objects.requireNonNull(retry, "retry is required");
			Objects.requireNonNull(supersede, "supersede is required");
			Objects.requireNonNull(retention, "retention is required");
			if (!"superset-only".equals(supersede)) {
				throw new IllegalArgumentException("Only the superset-only supersede mode is supported");
			}
		}

	}

	/**
	 * The outbound rate limit of a publish target.
	 *
	 * @param permitsPerMinute the sustained request rate; defaults to 10
	 * @param burst the number of requests that may pass without waiting; defaults to 2
	 */
	public record PublishRate(@DefaultValue("10") int permitsPerMinute, @DefaultValue("2") int burst) {

		public PublishRate {
			if (permitsPerMinute < 1) {
				throw new IllegalArgumentException("permitsPerMinute must be at least 1");
			}
			if (burst < 1) {
				throw new IllegalArgumentException("burst must be at least 1");
			}
		}

	}

	/**
	 * The retry policy for {@code 429} and {@code 503} responses.
	 *
	 * @param maxAttempts the maximum number of upstream attempts per job; defaults to 20
	 * @param initialDelay the first backoff delay; defaults to 30 seconds
	 * @param maxDelay the maximum backoff delay; defaults to 30 minutes
	 */
	public record PublishRetry(@DefaultValue("20") int maxAttempts, @DefaultValue("30s") Duration initialDelay,
			@DefaultValue("30m") Duration maxDelay) {

		public PublishRetry {
			Objects.requireNonNull(initialDelay, "initialDelay is required");
			Objects.requireNonNull(maxDelay, "maxDelay is required");
			if (maxAttempts < 1) {
				throw new IllegalArgumentException("maxAttempts must be at least 1");
			}
			if (initialDelay.isNegative() || initialDelay.isZero()) {
				throw new IllegalArgumentException("initialDelay must be positive");
			}
			if (maxDelay.compareTo(initialDelay) < 0) {
				throw new IllegalArgumentException("maxDelay must not be shorter than initialDelay");
			}
		}

	}

	/**
	 * Retention of temporary bundles kept by the publisher proxy.
	 *
	 * @param failedBundles how long the bundle of a permanently failed job is kept for
	 * inspection; defaults to 7 days
	 */
	public record PublishRetention(@DefaultValue("7d") Duration failedBundles) {

		public PublishRetention {
			Objects.requireNonNull(failedBundles, "failedBundles is required");
			if (failedBundles.isNegative()) {
				throw new IllegalArgumentException("failedBundles must not be negative");
			}
		}

	}

}