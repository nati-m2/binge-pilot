# Append Slice(last step) + PAD mask + ArgMax to the merged decoder; output next_id [B,1] instead of logits.
import sys, numpy as np, onnx
from onnx import helper as h, TensorProto as T, numpy_helper as nh
src, dst, pad = sys.argv[1], sys.argv[2], int(sys.argv[3])
m = onnx.load(src); g = m.graph
vocab = int(sys.argv[4]) if len(sys.argv) > 4 else 65839; mask = np.zeros(vocab, np.float32); mask[pad] = -1e9
g.initializer.extend([nh.from_array(np.array([-1], np.int64), "am_s"), nh.from_array(np.array([2**62], np.int64), "am_e"),
                      nh.from_array(np.array([1], np.int64), "am_ax"), nh.from_array(mask, "am_mask")])
g.node.extend([h.make_node("Slice", ["logits", "am_s", "am_e", "am_ax"], ["am_last"]),
               h.make_node("Add", ["am_last", "am_mask"], ["am_masked"]),
               h.make_node("ArgMax", ["am_masked"], ["am_idx"], axis=2, keepdims=0)])
outs = [o for o in g.output if o.name != "logits"]
del g.output[:]; g.output.extend([h.make_tensor_value_info("am_idx", T.INT64, ["batch", 1])] + outs)
onnx.save(m, dst); print("ok", [o.name for o in g.output][:3])
