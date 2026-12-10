package am.ik.kagami.publish;

import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;

/**
 * A validated path in a Maven SNAPSHOT repository.
 * <p>
 * Two shapes are accepted:
 * <ul>
 * <li>version level: {@code <group path>/<artifact>/<version>/<file>}, where the version
 * must end with {@code -SNAPSHOT};</li>
 * <li>artifact level metadata: {@code <group path>/<artifact>/maven-metadata.xml} and its
 * checksum files, for which {@link #version()} is {@code null}.</li>
 * </ul>
 * A path that does not match either shape is rejected with {@code 400}. Release
 * deployments use the bundle flow, so a non-SNAPSHOT version is rejected as well.
 */
public final class SnapshotPath {

	private static final String METADATA_FILE = "maven-metadata.xml";

	private static final Set<String> CHECKSUM_SUFFIXES = Set.of("sha1", "md5", "sha256", "sha512");

	private final String groupId;

	private final String artifactId;

	private final @Nullable String version;

	private SnapshotPath(String groupId, String artifactId, @Nullable String version) {
		this.groupId = groupId;
		this.artifactId = artifactId;
		this.version = version;
	}

	/**
	 * Parse and validate a repository path.
	 * @param repositoryPath the path after the snapshot endpoint, without a leading slash
	 * @return the parsed path
	 */
	public static SnapshotPath parse(String repositoryPath) {
		if (repositoryPath == null || repositoryPath.isEmpty()) {
			throw reject("A snapshot repository path is required");
		}
		if (repositoryPath.indexOf('\\') >= 0) {
			throw reject("The snapshot repository path must not contain a backslash");
		}
		String[] segments = repositoryPath.split("/", -1);
		for (String segment : segments) {
			if (segment.isEmpty()) {
				throw reject("The snapshot repository path must not contain an empty segment");
			}
			if (".".equals(segment) || "..".equals(segment)) {
				throw reject("The snapshot repository path must not contain a traversal segment");
			}
		}
		String last = segments[segments.length - 1];
		if (isMetadataFile(last)) {
			if (segments.length >= 4 && segments[segments.length - 2].endsWith("-SNAPSHOT")) {
				return versionLevel(segments);
			}
			if (segments.length >= 3) {
				return artifactLevel(segments);
			}
			throw reject("The snapshot repository path must be <group>/<artifact>/<version>/<file>");
		}
		return versionLevel(segments);
	}

	private static SnapshotPath versionLevel(String[] segments) {
		int length = segments.length;
		if (length < 4) {
			throw reject("The snapshot repository path must be <group>/<artifact>/<version>/<file>");
		}
		String version = segments[length - 2];
		if (!version.endsWith("-SNAPSHOT")) {
			throw reject(
					"The version %s is not a SNAPSHOT; release deployments use the bundle upload".formatted(version));
		}
		return new SnapshotPath(group(segments, length - 3), segments[length - 3], version);
	}

	private static SnapshotPath artifactLevel(String[] segments) {
		int length = segments.length;
		return new SnapshotPath(group(segments, length - 2), segments[length - 2], null);
	}

	private static String group(String[] segments, int endExclusive) {
		return String.join(".", java.util.Arrays.copyOfRange(segments, 0, endExclusive));
	}

	private static boolean isMetadataFile(String segment) {
		if (METADATA_FILE.equals(segment)) {
			return true;
		}
		return segment.startsWith(METADATA_FILE + ".")
				&& CHECKSUM_SUFFIXES.contains(segment.substring(METADATA_FILE.length() + 1));
	}

	private static PublishRejectedException reject(String message) {
		return new PublishRejectedException(HttpStatus.BAD_REQUEST, message);
	}

	/**
	 * The group ID, with the path segments joined by dots.
	 * @return the group ID
	 */
	public String groupId() {
		return this.groupId;
	}

	/**
	 * The artifact ID.
	 * @return the artifact ID
	 */
	public String artifactId() {
		return this.artifactId;
	}

	/**
	 * The version, or {@code null} for artifact level metadata.
	 * @return the version or {@code null}
	 */
	public @Nullable String version() {
		return this.version;
	}

	/**
	 * Whether this path addresses a version directory.
	 * @return {@code true} for a version level path
	 */
	public boolean versionLevel() {
		return this.version != null;
	}

}
