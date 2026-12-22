//! Clean-up filters for a photographed or scanned page.
//!
//! Every filter reads and writes interleaved RGB8. The tone filters (`Vivid`, `Contrast`, …) map
//! each pixel on its own from whole-image statistics. The document filters (`Clean`,
//! `BlackWhite`) first estimate the paper's brightness across the page, so a shadow or a lamp's
//! yellow cast is divided out before anything is thresholded.

/// A look the app offers after a scan.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Filter {
    /// The picture as taken.
    Original,
    /// White paper, dark ink, shadows and colour casts removed. Keeps coloured ink and stamps.
    Clean,
    /// Stronger colours and contrast.
    Vivid,
    /// Lifts dull colours most and leaves strong ones nearly alone, so skin doesn't turn orange.
    Vibrant,
    /// Full tonal range with a steep middle; colours keep their strength.
    Contrast,
    /// Lifts the middle tones of a picture taken in poor light.
    Brighten,
    Greyscale,
    /// Pure black and white, for text: the smallest file.
    BlackWhite,
}

impl Filter {
    pub const ALL: [(&'static str, Filter); 8] = [
        ("original", Filter::Original),
        ("clean", Filter::Clean),
        ("vivid", Filter::Vivid),
        ("vibrant", Filter::Vibrant),
        ("contrast", Filter::Contrast),
        ("brighten", Filter::Brighten),
        ("greyscale", Filter::Greyscale),
        ("bw", Filter::BlackWhite),
    ];

    pub fn parse(name: &str) -> Option<Self> {
        Self::ALL.iter().find(|(n, _)| *n == name).map(|(_, f)| *f)
    }

    /// Whether the result has no colour, so it can be stored as one channel.
    pub fn is_grey(self) -> bool {
        matches!(self, Filter::Greyscale | Filter::BlackWhite)
    }
}

/// Apply `filter` in place to `width` pixels per row of RGB8.
pub fn apply(filter: Filter, rgb: &mut [u8], width: usize) {
    if width == 0 || rgb.len() < 3 {
        return;
    }
    match filter {
        Filter::Original => {}
        Filter::Clean => clean(rgb, width),
        Filter::BlackWhite => black_white(rgb, width),
        Filter::Vivid => {
            let curve = tone_curve(&levels(rgb, 0.005), 0.45, 1.0);
            each_pixel(rgb, |p| saturate(p.map(|v| look_up(&curve, v)), 1.4, 0.0));
        }
        Filter::Vibrant => {
            let curve = tone_curve(&(0.0, 255.0), 0.0, 0.92);
            each_pixel(rgb, |p| saturate(p.map(|v| look_up(&curve, v)), 1.1, 0.9));
        }
        Filter::Contrast => {
            let curve = tone_curve(&levels(rgb, 0.01), 0.8, 1.0);
            each_pixel(rgb, |p| p.map(|v| look_up(&curve, v)));
        }
        Filter::Brighten => {
            let curve = tone_curve(&levels(rgb, 0.002), 0.0, 0.7);
            each_pixel(rgb, |p| p.map(|v| look_up(&curve, v)));
        }
        Filter::Greyscale => {
            let curve = tone_curve(&levels(rgb, 0.005), 0.15, 1.0);
            each_pixel(rgb, |p| [look_up(&curve, luma(p)); 3]);
        }
    }
}

/// Rec. 601 luma, the weights JPEG itself uses.
fn luma([r, g, b]: [u8; 3]) -> u8 {
    ((u32::from(r) * 77 + u32::from(g) * 150 + u32::from(b) * 29 + 128) >> 8) as u8
}

fn look_up(table: &[u8; 256], v: u8) -> u8 {
    table.get(usize::from(v)).copied().unwrap_or(v)
}

fn to_u8(v: f32) -> u8 {
    v.round().clamp(0.0, 255.0) as u8
}

/// Run `f` over every pixel, on as many threads as the device has cores.
fn each_pixel(rgb: &mut [u8], f: impl Fn([u8; 3]) -> [u8; 3] + Sync) {
    each_row(rgb, 4096, |_, row| {
        for p in row.as_chunks_mut::<3>().0 {
            *p = f(*p);
        }
    });
}

/// Run `f(row index, row)` over rows of `width` pixels, split between threads.
fn each_row(rgb: &mut [u8], width: usize, f: impl Fn(usize, &mut [u8]) + Sync) {
    let stride = width.saturating_mul(3).max(3);
    let rows = rgb.len().div_ceil(stride);
    let threads = std::thread::available_parallelism().map_or(1, std::num::NonZero::get).min(8);
    let band = rows.div_ceil(threads).max(1);
    let f = &f;
    std::thread::scope(|s| {
        for (i, part) in rgb.chunks_mut(band.saturating_mul(stride)).enumerate() {
            s.spawn(move || {
                for (j, row) in part.chunks_mut(stride).enumerate() {
                    f(i * band + j, row);
                }
            });
        }
    });
}

fn histogram(values: impl Iterator<Item = u8>) -> [u32; 256] {
    let mut h = [0u32; 256];
    for v in values {
        if let Some(n) = h.get_mut(usize::from(v)) {
            *n = n.saturating_add(1);
        }
    }
    h
}

/// The value below which `part` (0..=1) of the counted samples lie.
fn percentile(h: &[u32; 256], part: f64) -> u8 {
    let total: u64 = h.iter().map(|n| u64::from(*n)).sum();
    let wanted = (total as f64 * part).ceil().max(1.0) as u64;
    let mut seen = 0u64;
    for (v, n) in h.iter().enumerate() {
        seen += u64::from(*n);
        if seen >= wanted {
            return v as u8;
        }
    }
    255
}

/// The black and white points, ignoring `clip` of the pixels at each end. A nearly flat picture
/// (a blank page) keeps its range: stretching it would only amplify noise.
fn levels(rgb: &[u8], clip: f64) -> (f32, f32) {
    let h = histogram(rgb.as_chunks::<3>().0.iter().map(|p| luma(*p)));
    let (lo, hi) = (f32::from(percentile(&h, clip)), f32::from(percentile(&h, 1.0 - clip)));
    if hi - lo < 48.0 { (0.0, 255.0) } else { (lo, hi) }
}

/// Stretch black point..white point to the full range, then a gamma (below 1 lifts the middle),
/// then an S-curve mixed in by `s_curve` (0 = none).
fn tone_curve(&(lo, hi): &(f32, f32), s_curve: f32, gamma: f32) -> [u8; 256] {
    std::array::from_fn(|v| {
        let x = ((v as f32 - lo) / (hi - lo)).clamp(0.0, 1.0).powf(gamma);
        let s = x * x * (3.0 - 2.0 * x);
        to_u8((x + (s - x) * s_curve) * 255.0)
    })
}

/// Scale a pixel's distance from its own grey by `gain`, plus up to `vibrance` more the less
/// saturated it already is.
fn saturate(p: [u8; 3], gain: f32, vibrance: f32) -> [u8; 3] {
    let [r, g, b] = p;
    let (max, min) = (r.max(g).max(b), r.min(g).min(b));
    let saturation = if max == 0 { 0.0 } else { f32::from(max - min) / f32::from(max) };
    let k = gain + vibrance * (1.0 - saturation);
    let grey = f32::from(luma(p));
    p.map(|v| to_u8(grey + (f32::from(v) - grey) * k))
}

/// The paper's colour across the page, on a coarse grid.
struct Paper {
    cols: usize,
    rows: usize,
    cell: usize,
    colour: Vec<[f32; 3]>,
}

impl Paper {
    /// The brightest tenth of each cell is taken as paper; cells full of ink borrow from their
    /// neighbours, and a floor keeps a photograph on the page from being bleached.
    fn estimate(rgb: &[u8], width: usize) -> Self {
        let height = rgb.len() / 3 / width;
        let cell = (width.max(height) / 48).max(4);
        let (cols, rows) = (width.div_ceil(cell), height.div_ceil(cell));
        let mut colour = Vec::with_capacity(cols * rows);
        for cy in 0..rows {
            for cx in 0..cols {
                let mut h = [[0u32; 256]; 3];
                for y in cy * cell..((cy + 1) * cell).min(height) {
                    let row = rgb.get((y * width + cx * cell) * 3..(y * width + ((cx + 1) * cell).min(width)) * 3).unwrap_or_default();
                    for p in row.as_chunks::<3>().0 {
                        for (h, v) in h.iter_mut().zip(p) {
                            if let Some(n) = h.get_mut(usize::from(*v)) {
                                *n += 1;
                            }
                        }
                    }
                }
                colour.push(h.map(|h| f32::from(percentile(&h, 0.9))));
            }
        }
        let mut paper = Self { cols, rows, cell, colour };
        let brightest = paper.colour.iter().map(|c| c[1]).fold(1.0, f32::max);
        paper.spread(|near| near.iter().fold([0.0; 3], |a: [f32; 3], c| std::array::from_fn(|i| a[i].max(c[i]))));
        for _ in 0..2 {
            paper.spread(|near| {
                let sum = near.iter().fold([0.0; 3], |a: [f32; 3], c| std::array::from_fn(|i| a[i] + c[i]));
                sum.map(|v| v / near.len().max(1) as f32)
            });
        }
        for c in &mut paper.colour {
            *c = c.map(|v| v.max(brightest * 0.45).max(1.0));
        }
        paper
    }

    /// Replace each cell by `f` of the cells within one step of it.
    fn spread(&mut self, f: impl Fn(&[[f32; 3]]) -> [f32; 3]) {
        let mut next = Vec::with_capacity(self.colour.len());
        let mut near = Vec::with_capacity(9);
        for y in 0..self.rows {
            for x in 0..self.cols {
                near.clear();
                for ny in y.saturating_sub(1)..(y + 2).min(self.rows) {
                    let row = ny * self.cols;
                    near.extend_from_slice(self.colour.get(row + x.saturating_sub(1)..row + (x + 2).min(self.cols)).unwrap_or_default());
                }
                next.push(f(&near));
            }
        }
        self.colour = next;
    }

    /// The two grid lines around pixel `at` and how far it is towards the second.
    fn between(&self, at: usize, count: usize) -> (usize, usize, f32) {
        let pos = ((at as f32 + 0.5) / self.cell as f32 - 0.5).max(0.0);
        let first = (pos as usize).min(count - 1);
        (first, (first + 1).min(count - 1), (pos - first as f32).min(1.0))
    }

    /// The paper colour under pixel (`x`, `y`), interpolated so cells leave no edges.
    fn at(&self, x: usize, y: usize) -> [f32; 3] {
        let (x0, x1, fx) = self.between(x, self.cols);
        let (y0, y1, fy) = self.between(y, self.rows);
        let cell = |cx: usize, cy: usize| self.colour.get(cy * self.cols + cx).copied().unwrap_or([255.0; 3]);
        let (a, b, c, d) = (cell(x0, y0), cell(x1, y0), cell(x0, y1), cell(x1, y1));
        std::array::from_fn(|i| {
            let top = a[i] + (b[i] - a[i]) * fx;
            let bottom = c[i] + (d[i] - c[i]) * fx;
            top + (bottom - top) * fy
        })
    }
}

/// Divide the paper out of the picture: paper becomes 1.0 everywhere, whatever the light.
fn flatten(rgb: &mut [u8], width: usize) {
    let paper = Paper::estimate(rgb, width);
    each_row(rgb, width, |y, row| {
        for (x, p) in row.as_chunks_mut::<3>().0.iter_mut().enumerate() {
            let under = paper.at(x, y);
            *p = std::array::from_fn(|i| to_u8(f32::from(p[i]) / under[i] * 240.0));
        }
    });
}

fn clean(rgb: &mut [u8], width: usize) {
    flatten(rgb, width);
    // Paper sits near 240 after `flatten`; grain just below it goes to white too.
    let curve = tone_curve(&(28.0, 222.0), 0.35, 1.0);
    each_pixel(rgb, |p| saturate(p.map(|v| look_up(&curve, v)), 1.2, 0.0));
}

fn black_white(rgb: &mut [u8], width: usize) {
    flatten(rgb, width);
    let h = histogram(rgb.as_chunks::<3>().0.iter().map(|p| luma(*p)));
    // A page with little ink has no clear valley to find, so the split stays where ink ends.
    let split = otsu(&h).clamp(130, 195);
    each_pixel(rgb, |p| if luma(p) > split { [255; 3] } else { [0; 3] });
}

/// Otsu's threshold: the split that best separates the histogram into two groups.
fn otsu(h: &[u32; 256]) -> u8 {
    let total: f64 = h.iter().map(|n| f64::from(*n)).sum();
    let sum: f64 = h.iter().enumerate().map(|(v, n)| v as f64 * f64::from(*n)).sum();
    let (mut below, mut below_sum, mut best, mut split) = (0.0, 0.0, 0.0, 0u8);
    for (v, n) in h.iter().enumerate() {
        below += f64::from(*n);
        below_sum += v as f64 * f64::from(*n);
        let above = total - below;
        if below > 0.0 && above > 0.0 {
            let apart = below_sum / below - (sum - below_sum) / above;
            let score = below * above * apart * apart;
            if score > best {
                (best, split) = (score, v as u8);
            }
        }
    }
    split
}

/// Turn RGB8 clockwise by `quarter_turns`; returns the pixels and the new width.
pub fn rotate(rgb: Vec<u8>, width: usize, quarter_turns: u8) -> (Vec<u8>, usize) {
    let turns = quarter_turns % 4;
    if turns == 0 || width == 0 {
        return (rgb, width);
    }
    let px = rgb.as_chunks::<3>().0;
    let height = px.len() / width;
    let (w, h) = if turns == 2 { (width, height) } else { (height, width) };
    let mut out = Vec::with_capacity(rgb.len());
    for y in 0..h {
        for x in 0..w {
            let from = match turns {
                1 => (height - 1 - x) * width + y,
                2 => (height - 1 - y) * width + (width - 1 - x),
                _ => x * width + (width - 1 - y),
            };
            out.extend_from_slice(px.get(from).unwrap_or(&[255; 3]));
        }
    }
    (out, w)
}

#[cfg(test)]
mod tests {
    use super::*;

    const W: usize = 400;
    const H: usize = 600;

    /// A page lit from the left: yellowish paper falling to half its brightness, with ink strokes.
    fn shadowed_page() -> Vec<u8> {
        let mut out = Vec::new();
        for y in 0..H {
            for x in 0..W {
                let light = 1.0 - 0.5 * x as f32 / W as f32;
                let ink = y % 20 < 4 && x % 10 < 5;
                out.extend([230.0, 215.0, 180.0].map(|v: f32| to_u8(v * light * if ink { 0.25 } else { 1.0 })));
            }
        }
        out
    }

    fn pixel(rgb: &[u8], x: usize, y: usize) -> [u8; 3] {
        rgb.as_chunks::<3>().0[y * W + x]
    }

    fn colourfulness(rgb: &[u8]) -> u64 {
        rgb.as_chunks::<3>().0.iter().map(|p| u64::from(p.iter().max().unwrap() - p.iter().min().unwrap())).sum()
    }

    #[test]
    fn document_filters_whiten_shadowed_paper_and_keep_ink_dark() {
        for filter in [Filter::Clean, Filter::BlackWhite] {
            let mut page = shadowed_page();
            apply(filter, &mut page, W);
            for x in [7, 197, 387] {
                assert!(pixel(&page, x, 310).iter().all(|v| *v > 240), "{filter:?}: paper at {x} is {:?}", pixel(&page, x, 310));
            }
            for x in [2, 202, 382] {
                assert!(pixel(&page, x, 302).iter().all(|v| *v < 90), "{filter:?}: ink at {x} is {:?}", pixel(&page, x, 302));
            }
        }
    }

    #[test]
    fn a_blank_page_stays_blank() {
        for (name, filter) in Filter::ALL {
            let mut page = vec![200u8; W * H * 3];
            apply(filter, &mut page, W);
            assert!(page.iter().all(|v| *v > 150), "{name} darkened a blank page");
        }
    }

    #[test]
    fn vivid_and_vibrant_add_colour_and_vibrant_favours_dull_pixels() {
        let dull = [140u8, 130, 120];
        let strong = [220u8, 60, 40];
        let picture: Vec<u8> = [dull, strong, [10; 3], [245; 3]].iter().cycle().take(4000).flatten().copied().collect();
        for filter in [Filter::Vivid, Filter::Vibrant] {
            let mut out = picture.clone();
            apply(filter, &mut out, 100);
            assert!(colourfulness(&out) > colourfulness(&picture), "{filter:?}");
        }
        let gain = |p: [u8; 3]| {
            let after = saturate(p, 1.1, 0.9);
            let spread = |p: [u8; 3]| f32::from(p.iter().max().unwrap() - p.iter().min().unwrap());
            spread(after) / spread(p)
        };
        assert!(gain(dull) > gain(strong));
    }

    #[test]
    fn grey_filters_leave_no_colour() {
        for (name, filter) in Filter::ALL.into_iter().filter(|(_, f)| f.is_grey()) {
            let mut page = shadowed_page();
            apply(filter, &mut page, W);
            assert_eq!(colourfulness(&page), 0, "{name}");
        }
    }

    #[test]
    fn sizes_smaller_than_a_grid_cell_are_handled() {
        for (_, filter) in Filter::ALL {
            for (w, h) in [(1, 1), (1, 9), (9, 1), (5, 3)] {
                let mut page = vec![90u8; w * h * 3];
                apply(filter, &mut page, w);
                assert_eq!(page.len(), w * h * 3);
            }
        }
    }

    #[test]
    fn a_quarter_turn_moves_the_top_left_corner_to_the_top_right() {
        let page: Vec<u8> = (0..6u8).flat_map(|v| [v; 3]).collect(); // 3 wide: 012 / 345
        let (turned, w) = rotate(page.clone(), 3, 1);
        assert_eq!((w, turned.iter().step_by(3).copied().collect::<Vec<_>>()), (2, vec![3, 0, 4, 1, 5, 2]));
        let (back, w) = rotate(turned, 2, 3);
        assert_eq!((w, back), (3, page));
    }
}
