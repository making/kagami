package am.ik.kagami.publish;

import org.springframework.http.HttpStatus;

/**
 * A request rejected before it reached the upstream, for example because a coordinate
 * already has an owner that cannot be superseded.
 */
public class PublishRejectedException extends RuntimeException {

	private final HttpStatus status;

	public PublishRejectedException(HttpStatus status, String message) {
		super(message);
		this.status = status;
	}

	public HttpStatus status() {
		return this.status;
	}

}
