"""Render the trainer's confusion matrix as a PNG (true label on the vertical axis, predicted on the horizontal).

Usage (Windows Python with numpy + matplotlib, run from the repo root):
    python tools/plot_confmat.py [trainer/out/confusion_matrix.csv] [trainer/out/confusion_matrix.png]
"""
import csv
import sys

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
import numpy as np  # noqa: E402

src = sys.argv[1] if len(sys.argv) > 1 else "trainer/out/confusion_matrix.csv"
dst = sys.argv[2] if len(sys.argv) > 2 else "trainer/out/confusion_matrix.png"

with open(src, newline="") as f:
    rows = list(csv.reader(f))
names = rows[0][1:]
counts = np.array([[int(v) for v in r[1:]] for r in rows[1:]], dtype=float)
norm = counts / counts.sum(axis=1, keepdims=True)
acc = np.trace(counts) / counts.sum()

fig, ax = plt.subplots(figsize=(8, 7), dpi=150)
im = ax.imshow(norm, cmap="Blues", vmin=0.0, vmax=1.0)
fig.colorbar(im, ax=ax, fraction=0.046, pad=0.04)
ax.set_xticks(range(len(names)), names, rotation=45, ha="right")
ax.set_yticks(range(len(names)), names)
ax.set_xlabel("Predicted label")
ax.set_ylabel("True label")
ax.set_title(f"Held-out test set (n = {int(counts.sum())}), accuracy = {acc:.2%}")
for i in range(len(names)):
    for j in range(len(names)):
        ax.text(j, i, f"{norm[i, j]:.2f}\n({int(counts[i, j])})", ha="center", va="center", fontsize=8,
                color="white" if norm[i, j] > 0.5 else "black")
fig.tight_layout()
fig.savefig(dst)
print(f"wrote {dst}")
