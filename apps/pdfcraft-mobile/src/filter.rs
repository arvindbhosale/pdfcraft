//! Clean-up filters for a photographed or scanned page.
//!
//! Every filter reads interleaved RGB8. All but `Original` first divide the light out of the
//! picture (`flatten`): the paper's colour is followed across the page, so shadows and a lamp's
//! yellow cast go, while photographs and coloured areas on the page keep their tones. A picture
//! without paper keeps its light. Then detail lost to the lens is sharpened, and the look's
//! curve and colours are applied.

/// A look the app offers after a scan.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Filter {
    /// The picture as taken.
    Original,
    /// White paper, dark ink. Keeps coloured ink and stamps.
    Clean,
    /// Strong colours on white paper.
    Vivid,
    /// Lifts dull colours most and leaves strong ones nearly alone, so skin doesn't turn orange.
    Vibrant,
    /// Cream paper, dark grey ink and quiet colours: easy on the eyes.
    SoftTone,
    /// Text in full black with hard edges; coloured ink stays coloured.
    SharpBlack,
    /// Steep middle tones; colours keep their strength.
    Contrast,
    /// Lifts the middle tones of a picture taken in poor light.
    Brighten,
    /// Makes pencil, carbon copies and faded receipts readable.
    FaintText,
    Greyscale,
    /// Grey with nearly everything pushed to black or white, and smooth edges.
    ContrastBw,
    /// Pure black and white, for text: the smallest file.
    BlackWhite,
}

impl Filter {
    pub const ALL: [(&'static str, Filter); 12] = [
        ("original", Filter::Original),
        ("clean", Filter::Clean),
        ("vivid", Filter::Vivid),
        ("vibrant", Filter::Vibrant),
        ("soft", Filter::SoftTone),
        ("sharp-black", Filter::SharpBlack),
        ("contrast", Filter::Contrast),
        ("brighten", Filter::Brighten),
        ("faint", Filter::FaintText),
        ("greyscale", Filter::Greyscale),
        ("contrast-bw", Filter::ContrastBw),
        ("bw", Filter::BlackWhite),
    ];

    pub fn parse(name: &str) -> Option<Self> {
        Self::ALL.iter().find(|(n, _)| *n == name).map(|(_, f)| *f)
    }
}

/// A filtered picture: RGB8, or one grey channel.
pub struct Picture {
    pub pixels: Vec<u8>,
    pub width: usize,
    pub grey: bool,
}

/// Apply `filter` to `width` pixels per row of RGB8. Black and white comes out larger than it
/// went in when the picture is small; `preview` brings it back to its size, in greys.
pub fn apply(filter: Filter, mut rgb: Vec<u8>, width: usize, preview: bool) -> Picture {
    if width == 0 || rgb.len() < 3 || filter == Filter::Original {
        return Picture { pixels: rgb, width, grey: false };
    }
    // Most of the light is divided out even by the looks that keep some of the picture's mood.
    flatten(&mut rgb, width, if matches!(filter, Filter::Vibrant | Filter::SoftTone | Filter::Brighten) { 0.85 } else { 1.0 });
    if filter == Filter::BlackWhite {
        return black_white(&rgb, width, preview);
    }
    let strength = match filter {
        Filter::SharpBlack | Filter::ContrastBw => 1.6,
        Filter::Clean => 1.4,
        Filter::Contrast | Filter::FaintText => 1.1,
        Filter::SoftTone => 0.3,
        _ => 0.8,
    };
    sharpen::<3>(&mut rgb, width, strength);
    // Paper sits near `PAPER` now; grain just below it goes to white too.
    match filter {
        Filter::Vivid => {
            let curve = tone_curve(&(50.0, 224.0), 0.35, 1.0);
            each_pixel(&mut rgb, |p| saturate(p.map(|v| look_up(&curve, v)), 1.55, 0.25));
        }
        Filter::Vibrant => {
            let curve = tone_curve(&(10.0, 236.0), 0.1, 0.95);
            each_pixel(&mut rgb, |p| saturate(p.map(|v| look_up(&curve, v)), 1.1, 0.7));
        }
        Filter::SoftTone => {
            let curve = tone_curve(&(0.0, 232.0), 0.0, 0.85);
            each_pixel(&mut rgb, |p| {
                let p = saturate(p.map(|v| look_up(&curve, v)), 0.85, 0.0);
                let onto = |v: u8, top: f32| to_u8(40.0 + f32::from(v) / 255.0 * (top - 40.0));
                [onto(p[0], 253.0), onto(p[1], 249.0), onto(p[2], 240.0)]
            });
        }
        Filter::SharpBlack => {
            let curve = tone_curve(&(85.0, 218.0), 0.5, 1.0);
            each_pixel(&mut rgb, |p| {
                // Ink without a clear colour of its own is black ink, whatever the lens made of it.
                let (max, min) = (p[0].max(p[1]).max(p[2]), p[0].min(p[1]).min(p[2]));
                let colour = smooth(f32::from(max - min), 25.0, 80.0);
                let black = look_up(&curve, luma(p));
                let coloured = saturate(p, 1.3, 0.0);
                coloured.map(|v| to_u8(f32::from(black) + (f32::from(v.saturating_add(15)) - f32::from(black)) * colour))
            });
        }
        Filter::Contrast => {
            let curve = tone_curve(&(55.0, 222.0), 0.8, 1.0);
            each_pixel(&mut rgb, |p| p.map(|v| look_up(&curve, v)));
        }
        Filter::Brighten => {
            let curve = tone_curve(&(0.0, 232.0), 0.0, 0.7);
            each_pixel(&mut rgb, |p| p.map(|v| look_up(&curve, v)));
        }
        Filter::FaintText => {
            let curve = tone_curve(&(70.0, 228.0), 0.0, 2.4);
            each_pixel(&mut rgb, |p| saturate(p.map(|v| look_up(&curve, v)), 0.6, 0.0));
        }
        Filter::Greyscale | Filter::ContrastBw => {
            let curve = if filter == Filter::Greyscale { tone_curve(&(15.0, 234.0), 0.1, 1.0) } else { tone_curve(&(95.0, 212.0), 1.0, 1.1) };
            let pixels = rgb.as_chunks::<3>().0.iter().map(|p| look_up(&curve, luma(*p))).collect();
            return Picture { pixels, width, grey: true };
        }
        Filter::Original | Filter::Clean | Filter::BlackWhite => {
            let curve = tone_curve(&(55.0, 222.0), 0.35, 1.0);
            each_pixel(&mut rgb, |p| saturate(p.map(|v| look_up(&curve, v)), 1.15, 0.0));
        }
    }
    Picture { pixels: rgb, width, grey: false }
}

/// 0 up to `from`, 1 from `to`, and a smooth step between.
fn smooth(v: f32, from: f32, to: f32) -> f32 {
    let x = ((v - from) / (to - from)).clamp(0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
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
    each_row(rgb, 4096 * 3, |_, row| {
        for p in row.as_chunks_mut::<3>().0 {
            *p = f(*p);
        }
    });
}

/// Run `f(row index, row)` over rows of `stride` bytes, split between threads.
fn each_row(data: &mut [u8], stride: usize, f: impl Fn(usize, &mut [u8]) + Sync) {
    let stride = stride.max(1);
    let rows = data.len().div_ceil(stride);
    let threads = std::thread::available_parallelism().map_or(1, std::num::NonZero::get).min(8);
    let band = rows.div_ceil(threads).max(1);
    let f = &f;
    std::thread::scope(|s| {
        for (i, part) in data.chunks_mut(band.saturating_mul(stride)).enumerate() {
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

/// Where `flatten` puts paper: below white, so that sharpening has room.
const PAPER: f32 = 240.0;

/// A value for every cell of a coarse grid over the picture.
struct Grid<const N: usize> {
    cols: usize,
    rows: usize,
    cell: usize,
    values: Vec<[f32; N]>,
}

impl<const N: usize> Grid<N> {
    /// `f` of the pixels of each cell, given as the pieces of rows that make it up.
    fn of(data: &[u8], width: usize, cells: usize, f: impl Fn(&mut dyn Iterator<Item = &[[u8; N]]>) -> [f32; N]) -> Self {
        let px = data.as_chunks::<N>().0;
        let height = px.len() / width;
        let cell = (width.max(height) / cells).max(4);
        let (cols, rows) = (width.div_ceil(cell), height.div_ceil(cell));
        let mut values = Vec::with_capacity(cols * rows);
        for cy in 0..rows {
            for cx in 0..cols {
                let (left, right) = (cx * cell, ((cx + 1) * cell).min(width));
                let mut pieces = (cy * cell..((cy + 1) * cell).min(height)).map(|y| px.get(y * width + left..y * width + right).unwrap_or_default());
                values.push(f(&mut pieces));
            }
        }
        Self { cols, rows, cell, values }
    }

    /// The cells within one step of cell `i`, itself included.
    fn near(&self, i: usize) -> impl Iterator<Item = usize> + use<N> {
        let (cols, x, y) = (self.cols, i % self.cols, i / self.cols);
        let (left, right) = (x.saturating_sub(1), (x + 2).min(self.cols));
        (y.saturating_sub(1)..(y + 2).min(self.rows)).flat_map(move |ny| ny * cols + left..ny * cols + right)
    }

    /// The mean of the cells around `i` that `known` allows.
    fn mean_near(&self, i: usize, known: impl Fn(usize) -> bool) -> Option<[f32; N]> {
        let (mut sum, mut n) = ([0.0; N], 0.0f32);
        for v in self.near(i).filter(|j| known(*j)).filter_map(|j| self.values.get(j)) {
            sum = std::array::from_fn(|c| sum[c] + v[c]);
            n += 1.0;
        }
        (n > 0.0).then(|| sum.map(|v| v / n))
    }

    fn smoothed(&mut self) {
        self.values = (0..self.values.len()).filter_map(|i| self.mean_near(i, |_| true)).collect();
    }

    /// The two grid lines around pixel `at` and how far it is towards the second.
    fn between(&self, at: usize, count: usize) -> (usize, usize, f32) {
        let pos = ((at as f32 + 0.5) / self.cell as f32 - 0.5).max(0.0);
        let first = (pos as usize).min(count - 1);
        (first, (first + 1).min(count - 1), (pos - first as f32).min(1.0))
    }

    /// The value at pixel (`x`, `y`), interpolated so cells leave no edges.
    fn at(&self, x: usize, y: usize) -> [f32; N] {
        let (x0, x1, fx) = self.between(x, self.cols);
        let (y0, y1, fy) = self.between(y, self.rows);
        let cell = |cx: usize, cy: usize| self.values.get(cy * self.cols + cx).copied().unwrap_or([255.0; N]);
        let (a, b, c, d) = (cell(x0, y0), cell(x1, y0), cell(x0, y1), cell(x1, y1));
        std::array::from_fn(|i| {
            let top = a[i] + (b[i] - a[i]) * fx;
            let bottom = c[i] + (d[i] - c[i]) * fx;
            top + (bottom - top) * fy
        })
    }
}

fn brightness(c: [f32; 3]) -> f32 {
    c[0] * 0.3 + c[1] * 0.59 + c[2] * 0.11
}

/// How differently two cells are tinted, whatever their brightness.
fn tint_apart(a: [f32; 3], b: [f32; 3]) -> f32 {
    let (la, lb) = (brightness(a).max(1.0), brightness(b).max(1.0));
    (0..3).map(|i| (a[i] / la - b[i] / lb).abs()).fold(0.0, f32::max)
}

/// Whether paper can have this colour: anything from neutral to lamplight on yellow paper. Bluer,
/// greener or redder is a picture's sky, grass or skin, or coloured paper, which keeps its colour.
fn like_paper(c: [f32; 3]) -> bool {
    let light = brightness(c).max(1.0);
    let [r, g, b] = c.map(|v| v / light);
    (0.85..1.2).contains(&r) && (0.93..1.12).contains(&g) && b < 1.18
}

/// The colour of the paper, and the light on it, across the page.
///
/// Starting from the brightest even cell, paper is followed from cell to cell for as long as
/// brightness and tint change little by little, as light does. The edge of a photograph or a
/// coloured box is a jump, so those aren't taken for paper: under them the paper is filled in from
/// around them, and they keep their tones.
fn paper(rgb: &[u8], width: usize) -> Grid<3> {
    let mut grid = Grid::<3>::of(rgb, width, 80, |pieces| {
        let mut h = [[0u32; 256]; 3];
        for p in pieces.flatten() {
            for (h, v) in h.iter_mut().zip(p) {
                if let Some(n) = h.get_mut(usize::from(*v)) {
                    *n += 1;
                }
            }
        }
        let colour = h.map(|h| f32::from(percentile(&h, 0.85)));
        // Paper shows through between letters over a good part of a cell. A cell without that
        // is a picture's edge or the inside of a heavy stroke, and is marked by a negative.
        let floor = (colour[1] * 0.85) as usize;
        let (all, even) = h[1].iter().enumerate().fold((0, 0), |(all, even), (v, n)| (all + n, if v >= floor { even + n } else { even }));
        if f64::from(even) >= f64::from(all) * 0.35 { colour } else { colour.map(|v| -v - 1.0) }
    });
    let whole: Vec<bool> = grid.values.iter().map(|c| c[1] >= 0.0).collect();
    for c in &mut grid.values {
        *c = c.map(|v| if v < 0.0 { -v - 1.0 } else { v }.max(1.0));
    }
    let count = grid.values.len();
    let even: Vec<bool> = grid.values.iter().zip(&whole).map(|(c, whole)| *whole && like_paper(*c)).collect();
    let brightest_of = |allowed: &dyn Fn([f32; 3]) -> bool| {
        (0..count)
            .filter(|i| whole[*i] && allowed(grid.values[*i]))
            .max_by(|a, b| brightness(grid.values[*a]).total_cmp(&brightness(grid.values[*b])))
    };
    let top = brightest_of(&|_| true).map_or(0.0, |i| brightness(grid.values[i]));
    let Some(first) = brightest_of(&like_paper).filter(|i| brightness(grid.values[*i]) > top * 0.85) else { return no_paper(grid, rgb) };
    let brightest = grid.values[first];
    let mut is_paper = vec![false; count];
    is_paper[first] = true;
    let mut edge = vec![first];
    loop {
        while let Some(i) = edge.pop() {
            for j in grid.near(i) {
                let (from, to) = (grid.values[i], grid.values[j]);
                let step = brightness(to) / brightness(from);
                let follows = (0.78..=1.28).contains(&step) && tint_apart(from, to) < 0.09;
                if !is_paper[j] && even[j] && follows && tint_apart(brightest, to) < 0.15 && brightness(to) > brightness(brightest) * 0.2 {
                    is_paper[j] = true;
                    edge.push(j);
                }
            }
        }
        // Paper beyond a dark band is cut off from the rest; it looks like the paper filled in there.
        let filled = fill(&grid, &is_paper);
        for j in 0..count {
            let step = brightness(grid.values[j]) / brightness(filled[j]);
            if !is_paper[j] && even[j] && (0.9..=1.15).contains(&step) && tint_apart(grid.values[j], filled[j]) < 0.05 {
                is_paper[j] = true;
                edge.push(j);
            }
        }
        if edge.is_empty() {
            if is_paper.iter().filter(|p| **p).count() * 4 < count {
                return no_paper(grid, rgb);
            }
            grid.values = filled;
            grid.smoothed();
            return grid;
        }
    }
}

/// A picture with little or no paper in it: its white point everywhere, with no cast to remove.
fn no_paper(mut grid: Grid<3>, rgb: &[u8]) -> Grid<3> {
    let h = histogram(rgb.as_chunks::<3>().0.iter().map(|p| p[0].max(p[1]).max(p[2])));
    grid.values.fill([f32::from(percentile(&h, 0.99)).max(150.0); 3]);
    grid
}

/// The grid with every cell that isn't paper replaced from the nearest ones that are.
fn fill(grid: &Grid<3>, is_paper: &[bool]) -> Vec<[f32; 3]> {
    let mut out = Grid { values: grid.values.clone(), ..*grid };
    let mut known = is_paper.to_vec();
    loop {
        let next: Vec<(usize, [f32; 3])> =
            (0..known.len()).filter(|i| !known[*i]).filter_map(|i| Some((i, out.mean_near(i, |j| known[j])?))).collect();
        if next.is_empty() {
            break;
        }
        for (i, v) in next {
            out.values[i] = v;
            known[i] = true;
        }
    }
    // Filled cells met in the middle from different sides; even that out without touching paper.
    for _ in 0..8 {
        let next: Vec<_> =
            (0..known.len()).map(|i| if is_paper[i] { out.values[i] } else { out.mean_near(i, |_| true).unwrap_or(out.values[i]) }).collect();
        out.values = next;
    }
    out.values
}

/// Divide the paper out of the picture: paper becomes `PAPER` everywhere, whatever the light.
/// `strength` below 1 leaves some of the light in.
fn flatten(rgb: &mut [u8], width: usize, strength: f32) {
    let mut gain = paper(rgb, width);
    for c in &mut gain.values {
        *c = c.map(|v| (PAPER / v).powf(strength));
    }
    each_row(rgb, width * 3, |y, row| {
        for (x, p) in row.as_chunks_mut::<3>().0.iter_mut().enumerate() {
            let gain = gain.at(x, y);
            *p = std::array::from_fn(|i| to_u8(f32::from(p[i]) * gain[i]));
        }
    });
}

/// Bring back the detail a lens blurs: add what sets each pixel's brightness apart from its
/// surroundings. Differences of a few levels are noise and are left alone.
fn sharpen<const N: usize>(data: &mut [u8], width: usize, strength: f32) {
    let grey: Vec<u8> = data.as_chunks::<N>().0.iter().map(|p| if let [r, g, b] = p[..] { luma([r, g, b]) } else { p[0] }).collect();
    let height = grey.len() / width;
    // The lens blurs by a part of the page, so a larger picture needs a wider reach.
    let sigma = (width.max(height) as f32 / 2100.0).clamp(0.7, 2.2);
    let reach = (sigma * 2.5).ceil() as usize;
    let weights: Vec<f32> = (0..=reach).map(|i| (-((i * i) as f32) / (2.0 * sigma * sigma)).exp()).collect();
    let total = weights.iter().sum::<f32>() * 2.0 - 1.0;
    let weights: Vec<f32> = weights.iter().map(|w| w / total).collect();
    let line = |y: usize| grey.get(y * width..(y + 1) * width).unwrap_or_default();
    each_row(data, width * N, |y, row| {
        let mut across = vec![0.0f32; width];
        for (i, w) in weights.iter().enumerate() {
            for (sum, (a, b)) in across.iter_mut().zip(line(y.saturating_sub(i)).iter().zip(line((y + i).min(height - 1)))) {
                *sum += w * if i == 0 { f32::from(*a) } else { f32::from(*a) + f32::from(*b) };
            }
        }
        let at = |x: usize| across.get(x).copied().unwrap_or_default();
        for (x, (p, own)) in row.as_chunks_mut::<N>().0.iter_mut().zip(line(y)).enumerate() {
            let around: f32 =
                weights.iter().enumerate().map(|(i, w)| w * if i == 0 { at(x) } else { at(x.saturating_sub(i)) + at((x + i).min(width - 1)) }).sum();
            let apart = f32::from(*own) - around;
            let add = (apart.abs() - 2.5).max(0.0).copysign(apart) * strength;
            *p = p.map(|v| to_u8(f32::from(v) + add));
        }
    });
}

/// Twice as wide and high, by cubic interpolation.
fn double(grey: &[u8], width: usize) -> Vec<u8> {
    /// Catmull-Rom weights a quarter of a pixel past the second of four pixels.
    const W: [f32; 4] = [-0.070_312_5, 0.867_187_5, 0.226_562_5, -0.023_437_5];
    let height = grey.len() / width;
    let mut out = vec![0u8; width * height * 4];
    each_row(&mut out, width * 2, |y, row| {
        // The nearest four: two behind this half of the pixel, or two ahead of it.
        let four = |at: usize, count: usize| -> [usize; 4] {
            let (own, last) = (at / 2, count - 1);
            if at % 2 == 1 {
                [own.saturating_sub(1), own, (own + 1).min(last), (own + 2).min(last)]
            } else {
                [(own + 1).min(last), own, own.saturating_sub(1), own.saturating_sub(2)]
            }
        };
        let lines = four(y, height).map(|l| grey.get(l * width..(l + 1) * width).unwrap_or_default());
        let across: Vec<f32> = (0..width).map(|x| lines.iter().zip(W).map(|(l, w)| l.get(x).map_or(0.0, |v| f32::from(*v) * w)).sum()).collect();
        for (x, v) in row.iter_mut().enumerate() {
            *v = to_u8(four(x, width).iter().zip(W).map(|(from, w)| across.get(*from).copied().unwrap_or_default() * w).sum());
        }
    });
    out
}

/// A picture with its longest side above this has pixels enough for smooth letters in two tones.
const ENOUGH_FOR_TWO_TONES: usize = 3000;

/// Two tones throw away the greys that made small letters look smooth, so a small picture is
/// enlarged first: its greys become the finer shape of each letter.
fn black_white(rgb: &[u8], width: usize, preview: bool) -> Picture {
    let mut grey: Vec<u8> = rgb.as_chunks::<3>().0.iter().map(|p| luma(*p)).collect();
    let doubled = width.max(grey.len() / width) < ENOUGH_FOR_TWO_TONES;
    let large = if doubled { width * 2 } else { width };
    if doubled {
        grey = double(&grey, width);
    }
    sharpen::<1>(&mut grey, large, if doubled { 1.5 } else { 1.0 });
    // A page with little ink has no clear valley to find, so the split stays where ink ends.
    let split = f32::from(otsu(&histogram(grey.iter().copied())).clamp(130, 175));
    // Faint writing is judged against what is around it.
    let mut around = Grid::<1>::of(&grey, large, 80, |pieces| {
        let (sum, n) = pieces.flatten().fold((0.0, 0.0f32), |(sum, n), [v]| (sum + f32::from(*v), n + 1.0));
        [sum / n.max(1.0)]
    });
    around.smoothed();
    each_row(&mut grey, large, |y, row| {
        for (x, v) in row.iter_mut().enumerate() {
            let limit = split.max((around.at(x, y)[0] * 0.82).min(200.0));
            *v = if f32::from(*v) > limit { 255 } else { 0 };
        }
    });
    if !(doubled && preview) {
        return Picture { pixels: grey, width: large, grey: true };
    }
    let mut small = vec![0u8; grey.len() / 4];
    each_row(&mut small, width, |y, row| {
        for (x, v) in row.iter_mut().enumerate() {
            let at = |dx: usize, dy: usize| grey.get((y * 2 + dy) * large + x * 2 + dx).map_or(0, |v| u16::from(*v));
            *v = ((at(0, 0) + at(1, 0) + at(0, 1) + at(1, 1)) / 4) as u8;
        }
    });
    Picture { pixels: small, width, grey: true }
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

    fn look(filter: Filter, page: Vec<u8>, width: usize) -> Vec<u8> {
        let out = apply(filter, page, width, true);
        if out.grey { out.pixels.iter().flat_map(|v| [*v; 3]).collect() } else { out.pixels }
    }

    fn pixel(rgb: &[u8], x: usize, y: usize) -> [u8; 3] {
        rgb.as_chunks::<3>().0[y * W + x]
    }

    fn colourfulness(rgb: &[u8]) -> u64 {
        rgb.as_chunks::<3>().0.iter().map(|p| u64::from(p.iter().max().unwrap() - p.iter().min().unwrap())).sum()
    }

    #[test]
    fn document_filters_whiten_shadowed_paper_and_keep_ink_dark() {
        for filter in [Filter::Clean, Filter::Vivid, Filter::SharpBlack, Filter::Contrast, Filter::FaintText, Filter::ContrastBw, Filter::BlackWhite]
        {
            let page = look(filter, shadowed_page(), W);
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
            let page = look(filter, vec![200u8; W * H * 3], W);
            assert!(page.iter().all(|v| *v > 150), "{name} darkened a blank page");
        }
    }

    #[test]
    fn vivid_and_vibrant_add_colour_and_vibrant_favours_dull_pixels() {
        let dull = [140u8, 130, 120];
        let strong = [220u8, 60, 40];
        let picture: Vec<u8> = [dull, strong, [10; 3], [245; 3]].iter().cycle().take(4000).flatten().copied().collect();
        for filter in [Filter::Vivid, Filter::Vibrant] {
            let out = look(filter, picture.clone(), 100);
            assert!(colourfulness(&out) > colourfulness(&picture), "{filter:?}");
        }
        let gain = |p: [u8; 3]| {
            let after = saturate(p, 1.1, 0.9);
            let spread = |p: [u8; 3]| f32::from(p.iter().max().unwrap() - p.iter().min().unwrap());
            spread(after) / spread(p)
        };
        assert!(gain(dull) > gain(strong));
    }

    /// Neither a picture on the page nor one that fills the frame is paper to be whitened.
    #[test]
    fn pictures_keep_their_tones() {
        let (sky, skin) = ([90u8, 130, 200], [205u8, 150, 120]);
        let on_paper: Vec<u8> =
            (0..W * H).flat_map(|i| if (200..400).contains(&(i / W)) { if i % W < 200 { sky } else { skin } } else { [235; 3] }).collect();
        // Colours that run into each other, as an evening sky does: no edge tells them from paper.
        let blend =
            |i: usize| std::array::from_fn::<u8, 3, _>(|c| to_u8([130.0, 150.0, 210.0][c] - [70.0, 60.0, 150.0][c] * (i / W) as f32 / H as f32));
        let frame: Vec<u8> = (0..W * H).flat_map(|i| if i % W < 300 { blend(i) } else { skin }).collect();
        for page in [on_paper, frame] {
            for filter in [Filter::Clean, Filter::Vivid, Filter::SoftTone] {
                let out = look(filter, page.clone(), W);
                let (blue, warm) = (pixel(&out, 100, 210), pixel(&out, 350, 300));
                assert!(blue[2] > blue[0].saturating_add(30), "{filter:?}: sky is {blue:?}");
                assert!(warm[0] > warm[2].saturating_add(30), "{filter:?}: skin is {warm:?}");
            }
        }
    }

    #[test]
    fn sharpening_steepens_a_blurred_edge_and_leaves_grain_alone() {
        let edge: Vec<u8> = (0..W * 20).map(|i| (60 + (i % W).saturating_sub(197).min(6) * 25) as u8).collect();
        let mut sharp = edge.clone();
        sharpen::<1>(&mut sharp, W, 1.0);
        assert!(sharp[203] - sharp[197] > edge[203] - edge[197]);
        let grain: Vec<u8> = (0..W * 20).map(|i| 200 + (i % 2) as u8 * 3).collect();
        let mut out = grain.clone();
        sharpen::<1>(&mut out, W, 1.0);
        assert_eq!(out, grain);
    }

    #[test]
    fn faint_writing_survives_in_the_looks_made_for_it() {
        let page: Vec<u8> = (0..W * H).flat_map(|i| [if i / W % 20 < 4 && i % W % 10 < 5 { 180u8 } else { 230 }; 3]).collect();
        let darkness = |filter| 255 - pixel(&look(filter, page.clone(), W), 202, 302)[1];
        assert!(darkness(Filter::FaintText) > darkness(Filter::Clean));
        assert!(darkness(Filter::BlackWhite) > darkness(Filter::Clean));
    }

    #[test]
    fn sizes_smaller_than_a_grid_cell_are_handled() {
        for (_, filter) in Filter::ALL {
            for (w, h) in [(1, 1), (1, 9), (9, 1), (5, 3)] {
                assert_eq!(look(filter, vec![90u8; w * h * 3], w).len(), w * h * 3);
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
