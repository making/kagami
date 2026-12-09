package am.ik.kagami.publish;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Extracts the coordinates and the digest of a deployment bundle.
 * <p>
 * The bundle produced by {@code central-publishing-maven-plugin} is a plain zip whose
 * entries follow the standard Maven layout
 * {@code <group path>/<artifactId>/<version>/<files>}. There is no manifest, so the
 * coordinates are recovered from the entry paths.
 */
@Component
public class BundleInspector {

	/**
	 * Compute the SHA-256 digest of a file.
	 * @param file the file
	 * @return the lower-case hexadecimal digest
	 * @throws IOException if the file cannot be read
	 */
	public String sha256(Path file) throws IOException {
		MessageDigest digest = sha256Digest();
		try (InputStream inputStream = Files.newInputStream(file)) {
			byte[] buffer = new byte[8192];
			int read;
			while ((read = inputStream.read(buffer)) != -1) {
				digest.update(buffer, 0, read);
			}
		}
		return HexFormat.of().formatHex(digest.digest());
	}

	/**
	 * Extract the coordinates from the zip entries of a bundle.
	 * @param bundle the bundle file
	 * @return the coordinates, empty if no entry follows the Maven layout
	 * @throws IOException if the bundle cannot be read as a zip
	 */
	public Set<Gav> extractGavs(Path bundle) throws IOException {
		Set<Gav> gavs = new LinkedHashSet<>();
		try (ZipFile zipFile = new ZipFile(bundle.toFile())) {
			var entries = zipFile.entries();
			while (entries.hasMoreElements()) {
				ZipEntry entry = entries.nextElement();
				if (entry.isDirectory()) {
					continue;
				}
				Gav gav = gav(entry.getName());
				if (gav != null) {
					gavs.add(gav);
				}
			}
		}
		return gavs;
	}

	/**
	 * Parse the coordinate of a single entry path.
	 * @param path the entry path
	 * @return the coordinate, or {@code null} if the path does not follow the Maven
	 * layout
	 */
	static @Nullable Gav gav(String path) {
		if (path.startsWith("META-INF/") || path.startsWith("__MACOSX/")) {
			return null;
		}
		String[] segments = path.split("/");
		if (segments.length < 4) {
			return null;
		}
		String fileName = segments[segments.length - 1];
		if (fileName.isEmpty() || fileName.startsWith("maven-metadata.")) {
			return null;
		}
		String version = segments[segments.length - 2];
		String artifactId = segments[segments.length - 3];
		// A Maven version starts with a digit; this filters out paths such as
		// <group>/<artifact>/maven-metadata.xml that have no version segment
		if (version.isEmpty() || !Character.isDigit(version.charAt(0)) || artifactId.isEmpty()) {
			return null;
		}
		String[] groupSegments = Arrays.copyOfRange(segments, 0, segments.length - 3);
		if (groupSegments.length == 0) {
			return null;
		}
		String groupId = String.join(".", groupSegments);
		return Gav.builder().groupId(groupId).artifactId(artifactId).version(version).build();
	}

	/**
	 * A digest that produces the idempotency key of a bundle.
	 * @return a SHA-256 digest instance
	 */
	static MessageDigest sha256Digest() {
		try {
			return MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is not available", e);
		}
	}

}
