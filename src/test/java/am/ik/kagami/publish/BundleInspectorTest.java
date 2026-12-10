package am.ik.kagami.publish;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BundleInspectorTest {

	private final BundleInspector inspector = new BundleInspector();

	@TempDir
	Path temp;

	@Test
	void extractsEveryCoordinateFromTheStandardLayout() throws IOException {
		Path bundle = zip("com/example/demo/1.0.0/demo-1.0.0.pom", "com/example/demo/1.0.0/demo-1.0.0.jar",
				"com/example/nested/inner/2.0.0/inner-2.0.0.pom", "com/example/demo/maven-metadata.xml",
				"META-INF/MANIFEST.MF", "__MACOSX/com/example/demo/1.0.0/._demo-1.0.0.jar", "README.txt");

		assertThat(this.inspector.extractGavs(bundle)).containsExactlyInAnyOrder(
				new Gav("com.example", "demo", "1.0.0"), new Gav("com.example.nested", "inner", "2.0.0"));
	}

	@Test
	void ignoresPathsWithoutAVersionSegment() throws IOException {
		Path bundle = zip("com/example/demo/RELEASE/demo-RELEASE.pom", "com/example/demo/demo.pom",
				"com/example/demo/1.0.0/");

		assertThat(this.inspector.extractGavs(bundle)).isEmpty();
	}

	@Test
	void rejectsAFileThatIsNotAZip() throws IOException {
		Path bundle = Files.writeString(this.temp.resolve("bundle.zip"), "not a zip");

		assertThatThrownBy(() -> this.inspector.extractGavs(bundle)).isInstanceOf(ZipException.class);
	}

	private Path zip(String... entries) throws IOException {
		Path bundle = this.temp.resolve("bundle-" + System.nanoTime() + ".zip");
		try (OutputStream outputStream = Files.newOutputStream(bundle);
				ZipOutputStream zip = new ZipOutputStream(outputStream)) {
			for (String entry : entries) {
				zip.putNextEntry(new ZipEntry(entry));
				if (!entry.endsWith("/")) {
					zip.write("<project/>".getBytes());
				}
				zip.closeEntry();
			}
		}
		return bundle;
	}

}
