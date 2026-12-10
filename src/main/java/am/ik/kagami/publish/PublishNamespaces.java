package am.ik.kagami.publish;

import am.ik.kagami.KagamiProperties.PublishTarget;
import am.ik.kagami.token.KagamiJwtClaims;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The namespace rules that apply to a publish request: the group ID prefixes of the
 * target and, when the authenticated principal is a JWT with a non-empty
 * {@code kagami:namespaces} claim, the prefixes granted to the token.
 *
 * @param targetNamespaces the group ID prefixes the target accepts; empty accepts every
 * namespace
 * @param tokenNamespaces the group ID prefixes the token grants; empty imposes no
 * per-token restriction
 */
public record PublishNamespaces(List<String> targetNamespaces, List<String> tokenNamespaces) {

	public PublishNamespaces {
		targetNamespaces = targetNamespaces == null ? List.of() : List.copyOf(targetNamespaces);
		tokenNamespaces = tokenNamespaces == null ? List.of() : List.copyOf(tokenNamespaces);
	}

	/**
	 * Build the namespace rules of a request.
	 * @param target the publish target
	 * @param tokenNamespaces the group ID prefixes granted to the token
	 * @return the namespace rules
	 */
	public static PublishNamespaces of(PublishTarget target, List<String> tokenNamespaces) {
		return new PublishNamespaces(target.allowedNamespaces(), tokenNamespaces);
	}

	/**
	 * The group ID prefixes granted to a JWT token. An empty list means the token has no
	 * per-token namespace restriction.
	 * @param authentication the authenticated principal
	 * @return the token namespaces, or an empty list
	 */
	public static List<String> tokenNamespaces(Authentication authentication) {
		if (authentication instanceof JwtAuthenticationToken jwt) {
			List<String> namespaces = jwt.getToken().getClaimAsStringList(KagamiJwtClaims.NAMESPACES);
			return namespaces == null ? List.of() : namespaces;
		}
		return List.of();
	}

	/**
	 * Whether a group ID is equal to or below a namespace prefix.
	 * @param groupId the group ID
	 * @param namespace a group ID prefix
	 * @return {@code true} if the group ID is the namespace or starts with
	 * {@code namespace + "."}
	 */
	public static boolean isWithin(String groupId, String namespace) {
		return groupId.equals(namespace) || groupId.startsWith(namespace + ".");
	}

	/**
	 * Reject a group ID outside the target or token namespaces.
	 * @param groupId the group ID to check
	 */
	public void validate(String groupId) {
		if (!this.targetNamespaces.isEmpty() && this.targetNamespaces.stream().noneMatch(ns -> isWithin(groupId, ns))) {
			throw new PublishRejectedException(HttpStatus.FORBIDDEN,
					"The group ID %s is not in the allowed namespaces".formatted(groupId));
		}
		if (!this.tokenNamespaces.isEmpty() && this.tokenNamespaces.stream().noneMatch(ns -> isWithin(groupId, ns))) {
			throw new PublishRejectedException(HttpStatus.FORBIDDEN,
					"The group ID %s is not in the namespaces granted to the token".formatted(groupId));
		}
	}

}
