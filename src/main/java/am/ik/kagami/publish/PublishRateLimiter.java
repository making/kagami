package am.ik.kagami.publish;

import am.ik.kagami.KagamiProperties.PublishRate;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;

/**
 * An outbound token bucket shared by every job of a target.
 * <p>
 * The upstream limit is enforced per egress address, and every client of the proxy shares
 * Kagami's address, so there is one bucket per target rather than one per client. The
 * rate adapts with additive increase and multiplicative decrease: it returns to the
 * configured rate on sustained success and halves on {@code 429}.
 */
final class PublishRateLimiter {

	private final double permitsPerMinute;

	private final double burst;

	private final InstantSource clock;

	private double tokens;

	private Instant lastRefill;

	private double factor = 1.0;

	PublishRateLimiter(PublishRate rate, InstantSource clock) {
		this.permitsPerMinute = rate.permitsPerMinute();
		this.burst = rate.burst();
		this.tokens = this.burst;
		this.clock = clock;
		this.lastRefill = clock.instant();
	}

	/**
	 * Reserve one permit.
	 * @return the time to wait before the next call; zero when a permit is available
	 */
	synchronized Duration nextDelay() {
		Instant now = this.clock.instant();
		this.tokens = refilledTokens(now);
		this.lastRefill = now;
		if (this.tokens >= 1.0) {
			this.tokens -= 1.0;
			return Duration.ZERO;
		}
		double seconds = (1.0 - this.tokens) * 60.0 / currentEffectivePermitsPerMinute();
		return Duration.ofMillis((long) Math.ceil(seconds * 1000));
	}

	/**
	 * The current effective rate after adaptation.
	 * @return the permits per minute that would be granted now
	 */
	synchronized double effectivePermitsPerMinute() {
		return currentEffectivePermitsPerMinute();
	}

	/**
	 * The time until the next permit becomes available, without consuming one.
	 * @return the wait, zero when a permit is available now
	 */
	synchronized Duration nextPermitIn() {
		double available = refilledTokens(this.clock.instant());
		if (available >= 1.0) {
			return Duration.ZERO;
		}
		double seconds = (1.0 - available) * 60.0 / currentEffectivePermitsPerMinute();
		return Duration.ofMillis((long) Math.ceil(seconds * 1000));
	}

	private double refilledTokens(Instant now) {
		double elapsedMinutes = Duration.between(this.lastRefill, now).toMillis() / 60_000.0;
		return Math.min(this.burst, this.tokens + elapsedMinutes * this.permitsPerMinute * this.factor);
	}

	private double currentEffectivePermitsPerMinute() {
		return Math.max(this.permitsPerMinute * this.factor, 0.01);
	}

	/**
	 * Halve the rate after a throttled response.
	 */
	synchronized void onThrottled() {
		this.factor = Math.max(0.125, this.factor / 2);
		this.tokens = 0;
	}

	/**
	 * Recover the rate slowly after a successful call.
	 */
	synchronized void onSuccess() {
		this.factor = Math.min(1.0, this.factor * 1.05);
	}

}
