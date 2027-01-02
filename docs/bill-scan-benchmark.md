# Bill scan extraction benchmark

`BillScanTrainingTest` generates synthetic Indian textile invoices with known answers. The development
split has 720 bills (seed `20260811`); the fixed holdout has 480 (seed `20261119`). They share 12
layout families but use different fictional suppliers, GSTINs and independently generated bills.
Each split covers mixed units, dates, item and invoice discounts, intra/interstate GST, rounding,
transport, and numbered and wrapped line items. The last two layouts also simulate dropped rows,
an extra stamp row and some damaged numeric punctuation.

The benchmark feeds simulated OCR rows to the production parser. The optional SVGs illustrate the
printed invoices with different typefaces, rotation, lighting and stamps; the test does **not** OCR
those images. This measures extraction and profile learning, not ML Kit recognition, and does not
require installing OTA or starting an emulator. No images, generated dataset or model are bundled
with the app.

```sh
OTA_SCAN_SPLIT=dev OTA_SCAN_REPORT=/absolute/existing/directory/dev.csv \
  ./gradlew :app:testDebugUnitTest --rerun --tests '*BillScanTrainingTest'
OTA_SCAN_SPLIT=holdout OTA_SCAN_REPORT=/absolute/existing/directory/holdout.csv \
  ./gradlew :app:testDebugUnitTest --rerun --tests '*BillScanTrainingTest'
```

CSV values are exact-match **bill counts**, not item averages: every item in a field must match in
order. `profile_gstin` is the supplier GSTIN learned into the profile, not a form autofill field.
`all_fields` requires every scored field to match, including values whose printed row was lost.
`profile-learning.csv` separately scores a later, never-corrected invoice per supplier after zero
through five confirmed scans. `OTA_SCAN_MEASURE_ONLY=1` allows measuring an older parser without
enforcing the corpus regression floor. For an old revision, use the same test source.
