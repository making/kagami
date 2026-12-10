package am.ik.kagami.token.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;

/**
 * A {@link BearerTokenResolver} that also accepts HTTP Basic authentication and the
 * Sonatype {@code UserToken} scheme, whose password part is a JWT token. Basic allows the
 * standard Maven {@code settings.xml} {@code <server>} configuration with
 * {@code <username>} / {@code <password>} to be used for accessing private repositories.
 * {@code UserToken} is what {@code central-publishing-maven-plugin} sends, encoded as
 * {@code base64(<username>:<credential>)}. In both schemes the username part is ignored
 * and the password part is treated as the bearer token.
 */
public class BasicToBearerTokenResolver implements BearerTokenResolver {

	private static final String BASIC_PREFIX = "Basic ";

	private static final String USER_TOKEN_PREFIX = "UserToken ";

	private final BearerTokenResolver delegate = new DefaultBearerTokenResolver();

	@Override
	public @Nullable String resolve(HttpServletRequest request) {
		String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (authorization != null && authorization.regionMatches(true, 0, BASIC_PREFIX, 0, BASIC_PREFIX.length())) {
			return resolveFromBasic(authorization.substring(BASIC_PREFIX.length()));
		}
		if (authorization != null
				&& authorization.regionMatches(true, 0, USER_TOKEN_PREFIX, 0, USER_TOKEN_PREFIX.length())) {
			return resolveFromBasic(authorization.substring(USER_TOKEN_PREFIX.length()));
		}
		return this.delegate.resolve(request);
	}

	private @Nullable String resolveFromBasic(String encodedCredentials) {
		byte[] decoded;
		try {
			decoded = Base64.getDecoder().decode(encodedCredentials.trim());
		}
		catch (IllegalArgumentException ignored) {
			return null;
		}
		String credentials = new String(decoded, StandardCharsets.UTF_8);
		int delimiter = credentials.indexOf(':');
		if (delimiter < 0) {
			return null;
		}
		String token = credentials.substring(delimiter + 1);
		return token.isEmpty() ? null : token;
	}

}
