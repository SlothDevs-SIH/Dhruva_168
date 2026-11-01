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
    x, y, v, _ = f.get_state()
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

    x, y, _, _ = f.get_state()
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
    before_x, before_y, _, _ = f.get_state()
    true_x = before_x + 80  # GPS disagrees by 80m
    f.update_gps_position(true_x, before_y, 5.0)
    after_x, _, _, _ = f.get_state()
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

    before_x, before_y, _, _ = f.get_state()
    drifted_x = before_x + 900
    f.update_gps_position(drifted_x, before_y, 100.0)
    after_x, _, _, _ = f.get_state()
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
    x, y, _, _ = f.get_state()
    drift_distance = math.hypot(x, y)
    assert drift_distance < 10, (
        f"position shouldn't creep forward from asymmetric deadband clamping: "
        f"drifted {drift_distance:.2f}m"
    )


def test_scenario6_bias_calibrates_during_gps_available_driving():
    """The trained speed model consistently over-reports by +2 m/s (a
    stand-in for a real systematic model bias). While GPS is live, both
    the true (GPS-derived) speed and the model's biased reading are fed in
    every tick — the filter should learn a bias state close to +2, not
    just track position accurately."""
    f = UnscentedFusionFilter()
    dt = 0.1
    true_v = 10.0
    model_bias = 2.0
    for _ in range(200):  # 20s of GPS-aided driving
        f.predict(0.0, dt)
        f.update_velocity_observation(true_v, 0.8)  # unbiased GPS speed
        f.update_model_velocity_observation(true_v + model_bias, 2.0)  # biased model reading
    _, _, v, b = f.get_state()
    assert abs(v - true_v) < 1.5, f"true velocity should still track GPS, got {v:.2f}"
    assert abs(b - model_bias) < 1.0, f"bias should calibrate toward +{model_bias}, got {b:.2f}"


def test_scenario7_calibrated_bias_corrects_blackout_dead_reckoning():
    """The real payoff: after calibrating a known model bias during
    GPS-available driving, a subsequent GNSS blackout that only has the
    (still-biased) model reading available should still recover close to
    the true speed, because the filter subtracts its learned bias."""
    f = UnscentedFusionFilter()
    dt = 0.1
    true_v = 10.0
    model_bias = 2.0

    # Phase 1: GPS-aided calibration.
    for _ in range(200):
        f.predict(0.0, dt)
        f.update_velocity_observation(true_v, 0.8)
        f.update_model_velocity_observation(true_v + model_bias, 2.0)

    # Phase 2: blackout — only the (still biased) model reading available.
    for _ in range(100):  # 10s
        f.predict(0.0, dt)
        f.update_model_velocity_observation(true_v + model_bias, 2.0)

    _, _, v, _ = f.get_state()
    assert abs(v - true_v) < 1.5, (
        f"a pre-calibrated bias should de-bias the model reading during a blackout: "
        f"expected v near {true_v}, got {v:.2f} (raw biased reading would be {true_v + model_bias})"
    )


def test_scenario8_no_calibration_cannot_disambiguate_v_from_b():
    """Control for scenario 7, and a genuine observability check: with NO
    prior GPS-aided calibration, feeding only the combined model reading
    (h(state) = v + b) can correctly recover the SUM v+b (that's the
    literal quantity being measured), but has no mathematical way to
    attribute it correctly between v and b individually — v and b are not
    jointly observable from a single scalar sum without an independent
    reference (GPS) breaking the symmetry at some point. This is what
    proves scenario 7's improvement genuinely comes from GPS-aided
    calibration providing that independent reference, not from the joint
    update somehow already knowing how to split credit correctly."""
    f = UnscentedFusionFilter()
    dt = 0.1
    true_v = 10.0
    model_bias = 2.0
    for _ in range(100):  # blackout from the very start, no calibration phase
        f.predict(0.0, dt)
        f.update_model_velocity_observation(true_v + model_bias, 2.0)
    _, _, v, b = f.get_state()
    assert abs((v + b) - (true_v + model_bias)) < 0.5, (
        f"the observable sum v+b should still converge to the measured reading: "
        f"got v+b={v + b:.2f}, expected ~{true_v + model_bias}"
    )
    assert abs(v - true_v) > 1.0, (
        f"but v alone should NOT correctly land near the true speed without GPS to "
        f"disambiguate — got v={v:.2f}, which would wrongly suggest this works without "
        f"calibration"
    )


def test_scenario9_zero_velocity_observation_does_not_perturb_bias():
    """A confirmed-zero (ZUPT) reading via update_velocity_observation(0, ...)
    carries no information about the model's bias — b should stay exactly
    where it was, not get nudged by cross-covariance noise."""
    f = UnscentedFusionFilter()
    dt = 0.1
    # Calibrate a bias first.
    for _ in range(200):
        f.predict(0.0, dt)
        f.update_velocity_observation(10.0, 0.8)
        f.update_model_velocity_observation(12.0, 2.0)
    _, _, _, b_before = f.get_state()

    # Now stop and confirm stationary via the zero path many times.
    for _ in range(50):
        f.predict(0.0, dt)
        f.update_velocity_observation(0.0, 0.3)
    _, _, _, b_after = f.get_state()

    assert abs(b_after - b_before) < 0.05, (
        f"a confirmed-zero reading shouldn't move the bias estimate: "
        f"before={b_before:.3f} after={b_after:.3f}"
    )


if __name__ == "__main__":
    raise SystemExit(pytest.main([__file__, "-v"]))
