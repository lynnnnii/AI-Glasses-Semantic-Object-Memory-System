"""CV v2 models from the team's v8 weights (best.pt, team-internal: never commit the outputs).

  python tools/export_v2.py <best.pt> <out_dir>

Writes
  best_rect.onnx  input 1x3x672x384 (portrait, matches the glasses' 504x896 aspect, no letterbox padding)
                  outputs output0 [1,300,6] + feat_p3 [1,64,84,48] + feat_p4 [1,128,42,24] (appearance features)
  best_roi.onnx   input 1x3x320x320, output0 only (second pass on the crop around a hand)

feat_p3/feat_p4 are the neck outputs that feed the Detect head, exposed the same way as the team's
best_feat.onnx (Identity nodes on /model.16 and /model.19 cv2 activations).
Needs ultralytics 8.4.x, onnx, onnxslim.
"""

import shutil
import sys
from pathlib import Path

import onnx
from onnx import helper
from ultralytics import YOLO

FEATS = {"feat_p3": "/model.16/cv2/act/Mul_output_0", "feat_p4": "/model.19/cv2/act/Mul_output_0"}


def export(pt: Path, imgsz, out: Path, feats: bool) -> None:
    # nms=False keeps the NMS-free end2end head (output0 [1,300,6]); without it 8.4.240 exports the raw head
    f = Path(YOLO(str(pt)).export(format="onnx", imgsz=imgsz, opset=17, simplify=True, nms=False, max_det=300))
    if feats:
        m = onnx.load(str(f))
        produced = {o for n in m.graph.node for o in n.output}
        for name, src in FEATS.items():
            if src not in produced:
                sys.exit(f"{src} not in graph: ultralytics version changed the node names")
            m.graph.node.append(helper.make_node("Identity", [src], [name], name=f"{name}_out"))
            m.graph.output.append(helper.make_empty_tensor_value_info(name))
        m = onnx.shape_inference.infer_shapes(m)
        onnx.checker.check_model(m)
        onnx.save(m, str(out))
        f.unlink()
    else:
        shutil.move(str(f), str(out))
    print("wrote", out)


if __name__ == "__main__":
    pt, out_dir = Path(sys.argv[1]), Path(sys.argv[2])
    out_dir.mkdir(parents=True, exist_ok=True)
    work = out_dir / "_work.pt"  # ultralytics writes next to the .pt; keep the source folder untouched
    shutil.copy(pt, work)
    export(work, (672, 384), out_dir / "best_rect.onnx", feats=True)
    export(work, 320, out_dir / "best_roi.onnx", feats=False)
    work.unlink()
