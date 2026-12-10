package am.ik.kagami.publish;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * A failure of an upstream publish call.
 * <p>
 * A retryable failure is a {@code 429}, a {@code 503}, or an I/O error whose outcome is
 * ambiguous. Every other response is terminal.
 */
public class CentralPublishException extends RuntimeException {

	private final boolean retryable;

	private final int statusCode;

	private final @Nullable Duration retryAfter;

	public CentralPublishException(String message, boolean retryable, int statusCode, @Nullable Duration retryAfter,
			@Nullable Throwable cause) {
		super(message, cause);
		this.retryable = retryable;
		this.statusCode = statusCode;
		this.retryAfter = retryAfter;
	}

	public boolean retryable() {
		return this.retryable;
	}

	/**
	 * The HTTP status, or {@code -1} when no response was received.
	 * @return the status code
	 */
	public int statusCode() {
		return this.statusCode;
	}

	public @Nullable Duration retryAfter() {
		return this.retryAfter;
	}

}
