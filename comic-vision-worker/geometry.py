"""Geometry shared by the CTD and Koharu paths. Points are in source pixels."""

import cv2
import numpy as np


def square(img, size, centered=True, fill=114):
    h, w = img.shape[:2]
    scale = size / max(h, w)
    nh, nw = max(1, round(h * scale)), max(1, round(w * scale))
    x, y = ((size - nw) // 2, (size - nh) // 2) if centered else (0, 0)
    buf = np.full((size, size, 3), fill, np.uint8)
    buf[y : y + nh, x : x + nw] = cv2.resize(img, (nw, nh))
    return buf, (x, y, nw, nh)


def corners(poly):
    """Keep an upright frame while straightening the smaller angle of rotation."""
    pts = cv2.boxPoints(cv2.minAreaRect(np.float32(poly)))
    start = (pts[:, 0] + pts[:, 1]).argmin()
    return np.roll(pts, -start, axis=0)


def shape(kind, polygon, score, width, height, source):
    poly = np.asarray(polygon).reshape(-1, 2)
    poly = cv2.approxPolyDP(np.float32(poly), max(1.0, cv2.arcLength(np.float32(poly), True) * 0.003), True)
    pts = np.clip(poly.reshape(-1, 2) / [width, height], 0, 1)
    return dict(
        kind=kind,
        polygon=pts.round(5).tolist(),
        confidence=round(float(score), 4),
        box=np.r_[pts.min(axis=0), pts.max(axis=0)].round(5).tolist(),
        source=source,
    )


def components(mask, min_area):
    contours, _ = cv2.findContours(mask.astype(np.uint8), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    return sorted(
        (c for c in contours if cv2.contourArea(c) >= min_area), key=cv2.contourArea, reverse=True
    )


def choose_parent(box, items):
    # Sample the inside of the line against the actual mask contour, not just its centre.
    x, y, r, b = box
    grid = [(x + (r - x) * i / 6, y + (b - y) * j / 6) for i in range(1, 6) for j in range(1, 6)]
    matches = []
    for item in items:
        l, t, right, bottom = item["box"]
        if r <= l or b <= t or x >= right or y >= bottom:
            continue
        polygon = item.get("polygon") or [[l, t], [right, t], [right, bottom], [l, bottom]]
        contour = np.float32(polygon)
        hits = sum(cv2.pointPolygonTest(contour, p, False) >= 0 for p in grid)
        if hits >= 10:
            matches.append((-hits, cv2.contourArea(contour), item["id"]))
    return min(matches)[-1] if matches else None


def direction_of(ink, orientation):
    if orientation in ("vertical", "horizontal"):
        return orientation
    h, w = ink.shape

    # Compare row / column occupancy. A square bubble can contain several vertical columns.
    def gaps(projection):
        ids = np.where(projection > max(1, projection.max() * 0.08))[0]
        if len(ids) < 2:
            return 0.0
        lengths = np.diff(ids) - 1
        return lengths[lengths >= max(2, len(projection) * 0.04)].sum() / len(projection)

    columns, rows = gaps(ink.sum(axis=0)), gaps(ink.sum(axis=1))
    if max(rows, columns) > 0.07 and 0.6 < h / w < 1.65 and abs(columns - rows) > 0.045:
        return "vertical" if columns > rows else "horizontal"
    return "vertical" if h > w * (1.15 if orientation == "mixed" else 1.35) else "horizontal"


def ink_mask(crop):
    gray = cv2.cvtColor(crop, cv2.COLOR_BGR2GRAY)
    mask = cv2.threshold(gray, 0, 1, cv2.THRESH_BINARY_INV | cv2.THRESH_OTSU)[1]
    return 1 - mask if mask.mean() > 0.55 else mask


def merge_fragments(lines, regions, w, h):
    """Join collinear CTD fragments before OCR so overlapping crops don't repeat glyphs."""
    parents = [r for r in regions if r["kind"] == "bubble"]
    panels = [r for r in regions if r["kind"] == "panel"]
    groups = {}
    for points in lines:
        low, high = points.min(axis=0), points.max(axis=0)
        box = (np.r_[low, high] / [w, h, w, h]).tolist()
        width, height = high - low
        axis = int(height > width)
        owner = choose_parent(box, parents) or choose_parent(box, panels)
        # Keep skewed quadrilaterals for perspective correction.
        if max(width, height) < 1.6 * min(width, height) or cv2.contourArea(points) < 0.83 * width * height:
            yield points
            continue
        groups.setdefault((owner, axis), []).append((low, high, points))
    for (_, axis), items in groups.items():
        # Consolidate only within one text axis and one bubble or panel.
        cross = 1 - axis
        ordered = sorted(items, key=lambda item: item[0][axis])
        joined = set()
        for start, (a, b, points) in enumerate(ordered):
            if start in joined:
                continue
            for i in range(start + 1, len(ordered)):
                if i in joined:
                    continue
                c, d, _ = ordered[i]
                thickness = min(b[cross] - a[cross], d[cross] - c[cross])
                gap = c[axis] - b[axis]
                overlap = min(b[cross], d[cross]) - max(a[cross], c[cross])
                if (
                    -thickness < gap <= 0.22 * thickness
                    and overlap > 0.8 * thickness
                    and max(b[cross] - a[cross], d[cross] - c[cross]) < 1.55 * thickness
                ):
                    a, b = np.minimum(a, c), np.maximum(b, d)
                    points = np.float32([a, [b[0], a[1]], b, [a[0], b[1]]])
                    joined.add(i)
            yield points
