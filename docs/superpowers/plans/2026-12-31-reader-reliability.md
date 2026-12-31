# Reader reliability improvements

Approved scope: the ten Kanti-inspired improvements; no other engine and no network model updates. Keep the existing multilingual Nano engine, Media3, Compose, library data, and signing identity.

1. PDF geometry and bounded extraction, EPUB chapter/page metadata and disk-backed section access. Preserve OCR and the six real-document tests; add explicit interleaved-column and long-document regressions.
2. Conservative speech normalization and semantic breaks in the existing language-aware plan. Preserve display text and stable character progress. Add multilingual golden cases and benchmark startup.
3. Native document intents, literal selected-text reading, and stronger generic website article extraction. Keep private-address rejection and bounded inputs. Add intent and extraction tests.
4. Persist speed, own the sleep deadline in the playback service, and adjust remaining/elapsed duration estimates without changing checkpoint semantics or export encoding. Tests cover valid options, rejected values, timer expiry and UI behavior.
5. System voice range callbacks, bounded synthesis cancellation, and measured responsiveness. Add repeat-interruption, long-document and continuity checks; measure memory and playback buffering. Avoid duplicating native models merely to isolate processes.
6. Integrate in an isolated branch, run Detekt, unit, native build, Android integration and evaluate benchmark checks; fix regressions before main. Document any target-device-only limitations. Do not publish a new release without separate instruction.
