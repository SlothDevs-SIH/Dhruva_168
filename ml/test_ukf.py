"""
Python port of app/src/fusion/selfTest.ts's 5 scenarios, run against ukf.py
instead of the TypeScript original. This is what validates that the port
in ukf.py is faithful before pipeline_eval.py's drift numbers can be
trusted — a subtly different port would produce plausible-looking but
meaningless numbers.

Run: pytest test_ukf.py -v
"""

import math
import pytest

from ukf import UnscentedFusionFilter


def test_scenario1_constant_velocity_dead_reckoning():
    """Driving due north at a constant 10 m/s for 10s with no GPS — pure
    dead reckoning should land close to (0, 100)."""
    f = UnscentedFusionFilter()
    dt = 0.1
    for _ in range(100):
        f.predict(0.0, dt)  # heading = due north (compass bearing)
        f.update_velocity_observation(10.0, 1.0)
    x, y, v = f.get_state()
    assert abs(x) < 1, f"x should stay near 0, got {x:.2f}"
    assert abs(y - 100) < 5, f"y should be near 100, got {y:.2f}"
    assert abs(v - 10) < 1, f"v should converge near 10, got {v:.2f}"


def test_scenario2_uncertainty_grows_then_shrinks():
    """Uncertainty grows during a GNSS outage, then shrinks the instant a
    GPS correction arrives — the confidence-circle behavior the UI
    depends on."""
    f = UnscentedFusionFilter()
    dt = 0.1
    uncertainty_before = f.get_position_uncertainty_m()
    for _ in range(50):
        f.predict(0.0, dt)
        f.update_velocity_observation(10.0, 1.0)
    uncertainty_during_outage = f.get_position_uncertainty_m()
    assert uncertainty_during_outage > uncertainty_before, (
        f"uncertainty should grow with no GPS: before={uncertainty_before:.2f} "
        f"during={uncertainty_during_outage:.2f}"
    )

    x, y, _ = f.get_state()
    f.update_gps_position(x, y, 3.0)
    uncertainty_after_fix = f.get_position_uncertainty_m()
    assert uncertainty_after_fix < uncertainty_during_outage, (
        f"uncertainty should shrink after a GPS fix: during={uncertainty_during_outage:.2f} "
        f"after={uncertainty_after_fix:.2f}"
    )


def test_scenario3_reacquisition_eases_in_not_snaps():
    """A single GPS fix disagreeing by 80m after a long outage should pull
    the estimate partway, not all the way, on the very first correction."""
    f = UnscentedFusionFilter()
    dt = 0.1
    for _ in range(300):  # 30s of dead reckoning growing uncertainty
        f.predict(0.0, dt)
        f.update_velocity_observation(10.0, 1.0)
    before_x, before_y, _ = f.get_state()
    true_x = before_x + 80  # GPS disagrees by 80m
    f.update_gps_position(true_x, before_y, 5.0)
    after_x, _, _ = f.get_state()
    moved_by = after_x - before_x
    assert 0 < moved_by < 80, f"should ease in partway, not snap fully: moved {moved_by:.1f}m of 80m"


def test_scenario4_covariance_collapse_regression():
    """REGRESSION TEST for the 2026-09-07 on-device crash. Minutes of
    stationary ticks (v=0 observations, repeated GPS fixes at the same
    true location) must NOT collapse position uncertainty so far that GPS
    loses the ability to correct a real error."""
    f = UnscentedFusionFilter()
    dt = 0.1
    for _ in range(1200):  # 2 minutes stationary, GPS confirming (0,0)
        f.predict(0.0, dt)
        f.update_velocity_observation(0.0, 4.0)
        f.update_gps_position(0.0, 0.0, 100.0)  # ~10m accuracy fix
    uncertainty_after_long_stationary = f.get_position_uncertainty_m()
    assert uncertainty_after_long_stationary > 1, (
        f"after 2min stationary, position uncertainty shouldn't collapse near zero: "
        f"got {uncertainty_after_long_stationary:.3f}"
    )

    before_x, before_y, _ = f.get_state()
    drifted_x = before_x + 900
    f.update_gps_position(drifted_x, before_y, 100.0)
    after_x, _, _ = f.get_state()
    corrected = after_x - before_x
    assert corrected > 50, (
        f"GPS should still meaningfully correct position after a long stationary run, "
        f"not be powerless: corrected only {corrected:.1f}m of 900m"
    )


def test_scenario5_no_asymmetric_deadband_drift():
    """REGRESSION TEST for a directional-bias bug: noisy near-zero velocity
    observations oscillating around a deadband, with a fixed heading,
    shouldn't cause position to creep in that direction."""
    f = UnscentedFusionFilter()
    dt = 0.1
    heading_rad = math.pi / 4  # fixed, arbitrary non-cardinal heading
    for i in range(300):
        noisy_v = 0.2 + 0.15 * math.sin(i * 0.7)
        f.predict(heading_rad, dt)
        f.update_velocity_observation(noisy_v, 1.0)
    x, y, _ = f.get_state()
    drift_distance = math.hypot(x, y)
    assert drift_distance < 10, (
        f"position shouldn't creep forward from asymmetric deadband clamping: "
        f"drifted {drift_distance:.2f}m"
    )


if __name__ == "__main__":
    raise SystemExit(pytest.main([__file__, "-v"]))
