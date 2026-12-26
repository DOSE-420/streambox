using System.Drawing.Drawing2D;

namespace StreamBoxAudio;

/// <summary>Shared look: dark panels, teal accent, condensed italic headings, white for the selected item.</summary>
static class Theme
{
    public static readonly Color Bg = Color.FromArgb(11, 15, 18);
    public static readonly Color Card = Color.FromArgb(18, 24, 28);
    public static readonly Color Input = Color.FromArgb(23, 32, 38);
    public static readonly Color Text = Color.FromArgb(242, 245, 247);
    public static readonly Color Muted = Color.FromArgb(126, 140, 148);
    public static readonly Color Accent = Color.FromArgb(45, 212, 191);
    public static readonly Color OnAccent = Color.FromArgb(6, 32, 28);
    public static readonly Color Danger = Color.FromArgb(248, 113, 113);

    static readonly bool HasCondensed =
        FontFamily.Families.Any(f => f.Name == "Bahnschrift SemiBold Condensed");

    /// <summary>Bold, condensed, italic: used for headings and the big status word.</summary>
    public static Font Display(float pt) =>
        new(HasCondensed ? "Bahnschrift SemiBold Condensed" : "Segoe UI Semibold", pt, FontStyle.Italic, GraphicsUnit.Point);

    public static Font Body(float pt, bool bold = false) =>
        new("Segoe UI", pt, bold ? FontStyle.Bold : FontStyle.Regular, GraphicsUnit.Point);

    public static Icon MakeIcon()
    {
        using var bmp = new Bitmap(64, 64);
        using (var g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            using var bg = new SolidBrush(Accent);
            using (var path = RoundedPanel.RoundRect(new Rectangle(0, 0, 63, 63), 16)) g.FillPath(bg, path);

            using var bar = new SolidBrush(OnAccent);
            int[] heights = { 16, 30, 44, 30, 16 };
            for (int i = 0; i < heights.Length; i++)
            {
                var r = new Rectangle(11 + i * 10, 32 - heights[i] / 2, 6, heights[i]);
                using var p = RoundedPanel.RoundRect(r, 3);
                g.FillPath(bar, p);
            }
        }
        return Icon.FromHandle(bmp.GetHicon());
    }
}

/// <summary>Panel with rounded corners. Children must use an opaque BackColor equal to <see cref="Fill"/>.</summary>
sealed class RoundedPanel : Panel
{
    public int Radius { get; set; } = 18;
    public Color Fill { get; set; } = Theme.Card;

    public RoundedPanel()
    {
        DoubleBuffered = true;
        SetStyle(ControlStyles.ResizeRedraw, true);
        BackColor = Theme.Bg;
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
        using var path = RoundRect(new Rectangle(0, 0, Width - 1, Height - 1), Radius);
        using var brush = new SolidBrush(Fill);
        e.Graphics.FillPath(brush, path);
        base.OnPaint(e);
    }

    public static GraphicsPath RoundRect(Rectangle r, int radius)
    {
        int d = radius * 2;
        var path = new GraphicsPath();
        path.AddArc(r.X, r.Y, d, d, 180, 90);
        path.AddArc(r.Right - d, r.Y, d, d, 270, 90);
        path.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
        path.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
        path.CloseFigure();
        return path;
    }
}

sealed class StatusDot : Control
{
    Color _tint = Theme.Muted;

    public Color Tint
    {
        get => _tint;
        set { _tint = value; Invalidate(); }
    }

    public StatusDot()
    {
        DoubleBuffered = true;
        BackColor = Theme.Card;
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        base.OnPaint(e);
        e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
        using var b = new SolidBrush(_tint);
        e.Graphics.FillEllipse(b, 0, 0, Width - 1, Height - 1);
    }
}

enum GlyphKind { Wave, Speaker, Wifi, Tune, Clock, Monitor, Phone, User, Check }

/// <summary>Small stroke icons drawn with GDI+ (no icon font needed, scales with DPI).</summary>
static class Glyphs
{
    public static void Draw(Graphics g, GlyphKind kind, RectangleF box, Color color, float stroke = 1.8f)
    {
        g.SmoothingMode = SmoothingMode.AntiAlias;
        float s = Math.Min(box.Width, box.Height) / 24f;
        float ox = box.X + (box.Width - 24f * s) / 2f;
        float oy = box.Y + (box.Height - 24f * s) / 2f;
        PointF P(float x, float y) => new(ox + x * s, oy + y * s);
        RectangleF R(float x, float y, float w, float h) => new(ox + x * s, oy + y * s, w * s, h * s);

        using var pen = new Pen(color, stroke * s) { StartCap = LineCap.Round, EndCap = LineCap.Round, LineJoin = LineJoin.Round };
        using var fill = new SolidBrush(color);

        switch (kind)
        {
            case GlyphKind.Wave:
                float[][] bars = { new[] { 4f, 9f, 15f }, new[] { 8f, 6f, 18f }, new[] { 12f, 3f, 21f }, new[] { 16f, 6f, 18f }, new[] { 20f, 9f, 15f } };
                foreach (var b in bars) g.DrawLine(pen, P(b[0], b[1]), P(b[0], b[2]));
                break;

            case GlyphKind.Speaker:
                g.DrawPolygon(pen, new[] { P(3, 9), P(7, 9), P(12, 5), P(12, 19), P(7, 15), P(3, 15) });
                g.DrawArc(pen, R(9, 8, 8, 8), -50, 100);
                g.DrawArc(pen, R(5, 4, 16, 16), -50, 100);
                break;

            case GlyphKind.Wifi:
                foreach (float r in new[] { 4f, 8f, 12f })
                    g.DrawArc(pen, R(12 - r, 19 - r, 2 * r, 2 * r), 225, 90);
                g.FillEllipse(fill, R(10.7f, 17.7f, 2.6f, 2.6f));
                break;

            case GlyphKind.Tune:
                float[][] rows = { new[] { 6f, 15f }, new[] { 12f, 8f }, new[] { 18f, 14f } };
                foreach (var r in rows)
                {
                    g.DrawLine(pen, P(4, r[0]), P(r[1] - 2.6f, r[0]));
                    g.DrawLine(pen, P(r[1] + 2.6f, r[0]), P(20, r[0]));
                    g.DrawEllipse(pen, R(r[1] - 2.3f, r[0] - 2.3f, 4.6f, 4.6f));
                }
                break;

            case GlyphKind.Clock:
                g.DrawEllipse(pen, R(3, 3, 18, 18));
                g.DrawLines(pen, new[] { P(12, 7), P(12, 12), P(16, 14) });
                break;

            case GlyphKind.Monitor:
                g.DrawRectangle(pen, ox + 3 * s, oy + 4 * s, 18 * s, 12 * s);
                g.DrawLine(pen, P(12, 16), P(12, 20));
                g.DrawLine(pen, P(8, 20), P(16, 20));
                break;

            case GlyphKind.Phone:
                g.DrawRectangle(pen, ox + 7 * s, oy + 2 * s, 10 * s, 20 * s);
                g.DrawLine(pen, P(11, 19), P(13, 19));
                break;

            case GlyphKind.User:
                g.DrawEllipse(pen, R(8.5f, 4.5f, 7, 7));
                g.DrawArc(pen, R(5, 14, 14, 12), 180, 180);
                break;

            case GlyphKind.Check:
                g.DrawLines(pen, new[] { P(5, 12.5f), P(10, 17.5f), P(19, 7) });
                break;
        }
    }
}

sealed class GlyphIcon : Control
{
    GlyphKind _kind;
    Color _tint = Theme.Muted;

    public GlyphKind Kind { get => _kind; set { _kind = value; Invalidate(); } }
    public Color Tint { get => _tint; set { _tint = value; Invalidate(); } }

    public GlyphIcon(GlyphKind kind, Color tint, Color back, int size = 22)
    {
        _kind = kind;
        _tint = tint;
        BackColor = back;
        Size = new Size(size, size);
        DoubleBuffered = true;
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        base.OnPaint(e);
        Glyphs.Draw(e.Graphics, _kind, new RectangleF(0, 0, Width, Height), _tint);
    }
}
