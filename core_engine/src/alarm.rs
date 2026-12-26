// core_engine/src/alarm.rs
//
// When the music alarm rings next.

use crate::metrics::stats::Zone;

const MINUTE: i64 = 60_000;
const DAY: i64 = 24 * 60 * MINUTE;

/// The first moment after `now` when it is `minutes` past midnight in `zone`, on one of `days` (bits
/// from Monday; none for any day).
pub fn next(now: i64, zone: &Zone, minutes: i64, days: u8) -> i64 {
    let today = (now + zone.offset_at(now)).div_euclid(DAY);
    (today..=today + 8)
        // The first day of 1970 was a Thursday.
        .filter(|day| days & 0x7F == 0 || days >> (day + 3).rem_euclid(7) & 1 == 1)
        .map(|day| {
            let local = day * DAY + minutes.clamp(0, 24 * 60 - 1) * MINUTE;
            // The offset is the one there will be then, which the clocks may change overnight. In the
            // hour they skip it rings when that hour would have been.
            let guess = local - zone.offset_at(local - zone.offset_at(now));
            local - zone.offset_at(guess)
        })
        .find(|at| *at > now)
        .unwrap_or(now + DAY)
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOUR: i64 = 60 * MINUTE;
    /// 2026-12-26 is a Saturday; 10:00 in Madrid.
    const SATURDAY: i64 = 1_798_275_600_000;
    /// 2027-03-28 01:00 UTC, when Madrid goes from +1 to +2.
    const SPRING: i64 = 1_806_195_600_000;

    fn madrid() -> Zone {
        serde_json::from_str(&format!("[[-9223372036854775808,{HOUR}],[{SPRING},{}]]", 2 * HOUR)).unwrap()
    }

    #[test]
    fn later_today_or_tomorrow() {
        assert_eq!(next(SATURDAY, &madrid(), 11 * 60, 0), SATURDAY + HOUR);
        assert_eq!(next(SATURDAY, &madrid(), 10 * 60, 0), SATURDAY + DAY);
        assert_eq!(next(SATURDAY, &madrid(), 9 * 60, 0), SATURDAY + 23 * HOUR);
    }

    #[test]
    fn only_on_its_days() {
        // Monday to Friday; and Saturday alone, which was an hour ago.
        assert_eq!(next(SATURDAY, &madrid(), 9 * 60, 0b001_1111), SATURDAY + 2 * DAY - HOUR);
        assert_eq!(next(SATURDAY, &madrid(), 9 * 60, 0b010_0000), SATURDAY + 7 * DAY - HOUR);
    }

    #[test]
    fn the_night_the_clocks_change_it_is_still_eight() {
        let evening = SPRING - 6 * HOUR;
        assert_eq!(next(evening, &madrid(), 8 * 60, 0), SPRING + 5 * HOUR);
    }
}
