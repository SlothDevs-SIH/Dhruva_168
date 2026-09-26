# DHRUVA Test Coverage — 2026-09-09

Both halves of the project (the React Native app and the Python ML/edge
tooling) went from essentially no automated tests to 80%+ coverage on every
source file, without changing any production logic.

## Summary

| Side | Before | After | Tests |
|---|---|---|---|
| `app/` (React Native / TypeScript) | ~5% stmts overall (one smoke test) | 98.31% stmts / 90.33% branch / 98.72% funcs / 98.9% lines | 174 |
| `ml/` (Python) | 0% (no test infra existed) | 95% stmts / 97% branch (263 stmts, 64 branches total) | 41 |

No source bugs were found in either pass. No production logic was changed —
only test files were added (plus `pytest`/`pytest-cov` recorded as a `ml/`
dependency, and `.coverage`/`.pytest_cache` added to `.gitignore`).

---

## app/ — React Native

Run with: `npx jest --coverage` (from `app/`)

| File | Before | After (Stmts / Branch / Funcs / Lines) |
|---|---|---|
| `App.tsx` | 6.91% | 96.85% / 86.11% / 100% / 98.02% |
| `src/useDhruvaFusion.ts` | 2.66% | 97.92% / 89.15% / 100% / 99.09% |
| `src/fusion/orientation.ts` | 1.58% | 96.82% / 97.5% / 100% / 96.61% |
| `src/fusion/speedModel.ts` | 5.88% | 100% / 100% / 100% / 100% |
| `src/fusion/stationaryGate.ts` | 16.66% | 100% / 100% / 100% / 100% |
| `src/fusion/unscentedKalmanFilter.ts` | 6.62% | 100% / 89.74% / 100% / 100% |
| `src/i18n/LanguageContext.tsx` | 7.69% | 100% / 87.5% / 100% / 100% |
| `src/i18n/LanguageSelectorModal.tsx` | 11.11% | 100% / 100% / 100% / 100% |
| `src/navigation/SearchBar.tsx` | 5.26% | 97.36% / 81.57% / 92.3% / 97.29% |
| `src/navigation/routing.ts` | 1.63% | 98.36% / 96.77% / 94.73% / 98.8% |
| `src/offline/offlinePack.ts` | 11.11% | 100% / 100% / 100% / 100% |

**Files added** (all colocated with their source, no new dependencies):
`__tests__/App.behavior.test.tsx`, `src/fusion/orientation.test.ts`,
`src/fusion/speedModel.test.ts`, `src/fusion/stationaryGate.test.ts`,
`src/fusion/unscentedKalmanFilter.test.ts`, `src/i18n/LanguageContext.test.tsx`,
`src/i18n/LanguageSelectorModal.test.tsx`, `src/navigation/SearchBar.test.tsx`,
`src/navigation/routing.test.ts`, `src/offline/offlinePack.test.ts`,
`src/useDhruvaFusion.test.tsx`.

### Notes

- `stationaryGate.ts` — the file behind the reverted "fix" that once broke
  real motion tracking on-device — was deliberately left untouched. Tests
  only characterize its current behavior (gyro is not a gate signal, by
  design); thresholds/logic were not modified.
- The `App.tsx` test pass found a real **testing-environment** gap (not a
  production bug): `SafeAreaProvider` never renders its children under Jest
  (no real layout event fires), so the pre-existing smoke test in
  `__tests__/App.test.tsx` never actually exercised `AppContent`'s body.
  Fixed with a local, test-file-only mock of `react-native-safe-area-context`
  in the new `App.behavior.test.tsx` — no production code changed.
- Remaining uncovered lines are defensive/unreachable-in-practice guards
  (e.g. `orientation.ts:202-203`, `unscentedKalmanFilter.ts:179,216`,
  App.tsx's one Android-only branch, `useDhruvaFusion.ts:645,654-657`) —
  each would need already-corrupted internal state or an unrealistic input
  to trigger, and were intentionally left as-is rather than chased to 100%.

---

## ml/ — Python

Run with: `.venv\Scripts\python.exe -m pytest --cov=schema --cov=data_loader --cov=edge_engine --cov-branch` (from `ml/`)

| File | Stmts | Miss | Branch | BrPart | Cover |
|---|---|---|---|---|---|
| `schema.py` | 58 | 0 | 16 | 0 | 100% |
| `data_loader.py` | 82 | 4 | 32 | 1 | 94% |
| `edge_engine.py` | 123 | 8 | 16 | 1 | 94% |
| **Total** | **263** | **12** | **64** | **2** | **95%** |

**Files added:** `test_schema.py`, `test_data_loader.py`, `test_edge_engine.py`
(all in `ml/`, matching the project's flat same-directory import style).
`pytest` and `pytest-cov` were installed into the existing `ml/.venv` and
recorded in `requirements.txt`.

### Notes

- `edge_engine.py`'s tests run against the **real** `speed_model.tflite`
  file and a real TensorFlow Lite interpreter — no mocking of the model
  itself, so these are genuine end-to-end checks of the standalone
  inference path (the "no phone required" deliverable), not just tests
  against fakes.
- Uncovered lines are all out-of-scope by design: each module's own
  `if __name__ == "__main__":` block (`data_loader.py:165-168`,
  `edge_engine.py:220`), and `edge_engine.py`'s `tflite_runtime` fallback
  path (`58-64`), which is only reachable if TensorFlow itself were
  uninstalled from the environment.
- Two independent test passes flagged the same real quirk (not a bug): raw
  IO-VNBD S-file headers contain a Greek "μ" (micro) character that can't
  round-trip through the `latin-1` encoding `load_pair`/`main()` read CSVs
  with. It doesn't raise or corrupt data — `detect_s_structure`/`normalize_s`
  only key off column position, count, and a couple of ASCII substrings —
  but it's worth knowing about if this code is extended later.

---

## What was NOT touched

- No production/source logic changed anywhere, in either language.
- No new runtime dependencies added to the app (`app/package.json`
  dependencies are unchanged — only devDependencies' existing jest/
  react-test-renderer toolchain was used).
- `train_speed_model.py` and `baseline_position_plot.py` in `ml/` were left
  out of scope — they're one-shot training/plotting scripts, lower value to
  unit-test than to just run and visually check.
