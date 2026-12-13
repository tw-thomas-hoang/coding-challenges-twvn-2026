# 0011: Floor capacity at the whole-gram booking boundary

- Status: Accepted, 2026-12-13
- Supersedes the startup-schema consequence in [ADR 0010](0010-exact-arithmetic-and-representation-bounds.md)
- Drivers: `exact-numbers`, `data-folder-is-truth`, `arrival-order` ([drivers](../drivers.md))

## Decision

Read non-negative capacity values as exact decimal kilograms and store their whole-gram floor as a signed 64-bit integer. Validate the floor at startup. The checked measurement, money, distance and booking representations in ADR 0010 still apply.

## Why the comparisons stay exact

[Brief §§2.1 and 2.3](../../../README.md#21-example-data) express capacity in kilograms and accept a parcel when there is enough room. The earlier loader accepted only capacities that converted exactly to whole grams. Booking does not need that restriction. The order-day weight and the sum of booked grams and incoming grams are integers. For any such integer `n` and non-negative decimal capacity `C` in grams, `n ≤ C` holds exactly when `n ≤ floor(C)`. The loader can therefore discard the fraction of a gram without changing exact fill, slip or `TOO_HEAVY`. This is the team's interpretation of the public capacity format.

## Bounds and verification

[The loader](../../src/last_minute/coding_challenge_4/shell/data.clj) rejects negative values and capacities at or above `9223372036854775.808 kg`, the first value whose floor exceeds signed long. It returns zero below `0.001 kg` before scaling, including for tiny positive exponents. For the remaining values it takes the floor and converts exactly to signed long. The [capacity regression](../../test/last_minute/coding_challenge_4/temporal_and_data_test.clj) covers a 1,500 g fit on a 1.5009 kg board, replay, slip, subgram rejection of a positive order and both sides of the upper bound. Run it through the [engine check](../reproduce.md#step-3-reach-the-judged-checksum-320e51cf).

The JSON decoder reads each capacity as a Java `BigDecimal` before the loader sees it, so the decimal exponent must fit in a signed 32-bit integer. A capacity of `1e-2147483647` kg loads as zero grams. A capacity of `1e-2147483648` kg stops startup with `Exponent overflow` before any order is read, although its floor would also be zero. [Brief §2.1](../../../README.md#21-example-data) leaves configuration limits open, and no realistic capacity needs such an exponent. So the team states the limit instead of classifying tokens before decoding.

Revisit the decision if bookings become fractional grams or the engine exposes the raw decimal capacity as part of its service contract.
