"""Build the Assignment 2 submission zip (stdlib only; run from the repo root).

    python3 tools/package_submission.py --video path/to/demo.mp4 [--out submission/assignment2.zip]

Layout produced (per the assignment's deliverables slide):
    project/     Android + trainer project sources (no build outputs, caches or local SDK paths)
    classifier/  har_model.txt, har_scale.txt (+ train/test feature files in LibSVM format)
    confmat/     confusion_matrix.png, confusion_matrix.csv, report.md
    video/       the 1-min demo video (if --video is given)
    spec/        spec.md (+ spec.pdf if present)
"""
import argparse
import os
import sys
import zipfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

EXCLUDED_DIRS = {".git", ".gradle", ".kotlin", ".idea", "build", "captures", "submission", "out", "__pycache__"}
EXCLUDED_FILES = {"local.properties", ".DS_Store"}
EXCLUDED_EXTS = {".pdf", ".iml", ".zip", ".apk"}


def add_file(zf, src, arc):
    if not os.path.isfile(src):
        sys.exit(f"missing required file: {os.path.relpath(src, ROOT)}")
    zf.write(src, arc)
    print(f"  {arc}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--video", help="demo video file (1 min, >= 4 activity classes)")
    ap.add_argument("--out", default=os.path.join("submission", "assignment2.zip"))
    args = ap.parse_args()

    out = os.path.abspath(args.out)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zf:
        print("project/")
        for dirpath, dirnames, filenames in os.walk(ROOT):
            dirnames[:] = [d for d in dirnames if d not in EXCLUDED_DIRS]
            for name in filenames:
                if name in EXCLUDED_FILES or os.path.splitext(name)[1].lower() in EXCLUDED_EXTS:
                    continue
                src = os.path.join(dirpath, name)
                zf.write(src, os.path.join("project", os.path.relpath(src, ROOT)))

        print("classifier/")
        assets = os.path.join(ROOT, "app", "src", "main", "assets")
        trainer_out = os.path.join(ROOT, "trainer", "out")
        add_file(zf, os.path.join(assets, "har_model.txt"), "classifier/har_model.txt")
        add_file(zf, os.path.join(assets, "har_scale.txt"), "classifier/har_scale.txt")
        add_file(zf, os.path.join(trainer_out, "train.libsvm"), "classifier/train.libsvm")
        add_file(zf, os.path.join(trainer_out, "test.libsvm"), "classifier/test.libsvm")

        print("confmat/")
        add_file(zf, os.path.join(trainer_out, "confusion_matrix.png"), "confmat/confusion_matrix.png")
        add_file(zf, os.path.join(trainer_out, "confusion_matrix.csv"), "confmat/confusion_matrix.csv")
        add_file(zf, os.path.join(trainer_out, "report.md"), "confmat/report.md")

        print("spec/")
        add_file(zf, os.path.join(ROOT, "spec", "spec.md"), "spec/spec.md")
        pdf = os.path.join(ROOT, "spec", "spec.pdf")
        if os.path.isfile(pdf):
            add_file(zf, pdf, "spec/spec.pdf")

        print("video/")
        if args.video:
            add_file(zf, os.path.abspath(args.video), "video/" + os.path.basename(args.video))
        else:
            print("  (no --video given: add the demo video before submitting!)")

    print(f"wrote {out} ({os.path.getsize(out) / 1e6:.1f} MB)")


if __name__ == "__main__":
    main()
