package am.ik.kagami.support;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Converts user-supplied whole-number amounts into {@link Duration}s, rejecting values
 * outside an explicit range before they reach date arithmetic. Every caller states the
 * range it accepts, so an amount that would overflow the conversion or the following
 * instant arithmetic is rejected as invalid input instead of failing at the sink.
 */
public final class Durations {

	private Durations() {
	}

	/**
	 * Returns a duration of the given number of hours.
	 * @param hours the requested number of hours
	 * @param max the largest accepted duration
	 * @param label the input name used in the rejection message
	 * @return the duration
	 * @throws IllegalArgumentException if {@code hours} is outside {@code 1..max}
	 */
	public static Duration hours(long hours, Duration max, String label) {
		return requireRange(converted(label, "hours", max, () -> Duration.ofHours(hours)), max, label, "hours");
	}

	/**
	 * Returns a duration of the given number of days.
	 * @param days the requested number of days
	 * @param max the largest accepted duration
	 * @param label the input name used in the rejection message
	 * @return the duration
	 * @throws IllegalArgumentException if {@code days} is outside {@code 1..max}
	 */
	public static Duration days(long days, Duration max, String label) {
		return requireRange(converted(label, "days", max, () -> Duration.ofDays(days)), max, label, "days");
	}

	/**
	 * Returns a duration of the given number of 30-day months.
	 * @param months the requested number of months
	 * @param max the largest accepted duration
	 * @param label the input name used in the rejection message
	 * @return the duration
	 * @throws IllegalArgumentException if {@code months} is outside {@code 1..max}
	 */
	public static Duration months(long months, Duration max, String label) {
		return requireRange(converted(label, "months", max, () -> Duration.ofDays(Math.multiplyExact(months, 30))), max,
				label, "months");
	}

	private static Duration converted(String label, String unit, Duration max, Supplier<Duration> conversion) {
		try {
			return conversion.get();
		}
		catch (ArithmeticException e) {
			throw new IllegalArgumentException(message(label, max, unit), e);
		}
	}

	private static Duration requireRange(Duration value, Duration max, String label, String unit) {
		if (value.isZero() || value.isNegative() || value.compareTo(max) > 0) {
			throw new IllegalArgumentException(message(label, max, unit));
		}
		return value;
	}

	private static String message(String label, Duration max, String unit) {
		long maxInUnit = switch (unit) {
			case "months" -> max.toDays() / 30;
			case "days" -> max.toDays();
			default -> max.toHours();
		};
		return "%s must be between 1 and %d %s.".formatted(label, maxInUnit, unit);
	}

}
