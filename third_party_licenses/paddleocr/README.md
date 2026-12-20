# PaddleOCR PP-OCRv5 mobile

The text detector and recogniser in `app/src/main/assets/paddleocr`,
converted to NCNN's format. Copyright (c) PaddlePaddle Authors.
Licensed under the Apache License, Version 2.0 (`LICENSE-Apache-2.0.txt`
in this directory), separately from the GPL-3.0-or-later that covers
FindAPage's code. The conversion does not change the licence.

- Source of weights and dictionaries:
  [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR), downloaded with
  [PaddleX](https://github.com/PaddlePaddle/PaddleX) (both Apache-2.0).

## Files

| File | Model | Reads |
|---|---|---|
| `det.ncnn.*` | `PP-OCRv5_mobile_det` | text boxes (detector) |
| `latin_PP-OCRv5_mobile_rec.ncnn.*` | `latin_PP-OCRv5_mobile_rec` | Latin script: English, German, French, Polish, Turkish, … |

Every model is two files: `<name>.ncnn.param` (the layers, text) and
`<name>.ncnn.bin` (the weights, single precision).
The recogniser comes with its character dictionary,
`<model>_dict.txt`, taken from the model's upstream `inference.yml`.
SHA-256 of every file: `SHA256SUMS` in this directory
(`shasum -a 256 -c` in the assets directory checks them).

## Conversion

The files are Sheet's, unchanged. The ONNX files and the dictionary they
were made from are MakeACopy's (Apache-2.0,
[github.com/egdels/makeacopy](https://github.com/egdels/makeacopy)), whose
`scripts/` did steps 1 and 2. Step 3 is Sheet's
([github.com/egdels/sheet](https://github.com/egdels/sheet)).

1. Paddle inference weights downloaded with PaddleX
   (`download_paddleocr_v5_makeacopy_models.sh`).
2. Paddle to ONNX with [Paddle2ONNX](https://github.com/PaddlePaddle/Paddle2ONNX)
   (Apache-2.0), opset 11 (`convert_paddleocr_v5_all.sh`).
3. ONNX to NCNN with NCNN's converter
   [pnnx](https://github.com/Tencent/ncnn/tree/master/tools/pnnx)
   20261020, weights kept in single precision (`fp16=0`):
   `scripts/models_to_ncnn.sh <det|rec> <model.onnx> app/src/main/assets/paddleocr <name>`
   in Sheet.

Neither the Paddle weights nor the ONNX files are in FindAPage. The NCNN
layers the models use are listed in `native/layers.config`, from which
FindAPage's reduced NCNN is built.

## Trademarks

The Apache License 2.0 grants no trademark rights (section 6).
"PaddleOCR", "PaddlePaddle" and "PaddleX" are trademarks of their owners
(Baidu, Inc. and the PaddlePaddle authors). FindAPage is not affiliated with,
endorsed by or sponsored by them.
