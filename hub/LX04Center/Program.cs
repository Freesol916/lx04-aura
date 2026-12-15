using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Text;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace LX04Center
{
    internal static class Pal
    {
        public static readonly Color Bg = Color.FromArgb(10, 12, 17);
        public static readonly Color Side = Color.FromArgb(13, 16, 22);
        public static readonly Color Card = Color.FromArgb(21, 24, 32);
        public static readonly Color Card2 = Color.FromArgb(16, 19, 26);
        public static readonly Color Line = Color.FromArgb(34, 39, 51);
        public static readonly Color Text = Color.FromArgb(233, 237, 246);
        public static readonly Color Muted = Color.FromArgb(132, 141, 162);
        public static readonly Color Accent = Color.FromArgb(59, 130, 246);
        public static readonly Color Accent2 = Color.FromArgb(34, 211, 238);
        public static readonly Color Ok = Color.FromArgb(52, 211, 153);
        public static readonly Color Warn = Color.FromArgb(251, 191, 36);
        public static readonly Color Err = Color.FromArgb(248, 113, 113);
        public static readonly Color Violet = Color.FromArgb(139, 92, 246);
        public static readonly Color Btn = Color.FromArgb(31, 36, 47);
        public static readonly Color BtnHover = Color.FromArgb(44, 51, 66);
    }

    /// <summary>设计稿 1100x680；S 由窗口真实像素换算，字号统一用像素，保证几何与文字同比。</summary>
    internal static class Ui
    {
        public static float S = 1f;
        public static int P(double v) => (int)Math.Round(v * S);
        public static Point Pt(double x, double y) => new Point(P(x), P(y));
        public static Size Sz(double w, double h) => new Size(P(w), P(h));
        public static Font F(string family, float pt, FontStyle style = FontStyle.Regular)
            => new Font(family, Math.Max(6f, pt * 4f / 3f * S), style, GraphicsUnit.Pixel);
        public static Size Measure(string text, Font f, int maxW = 0, bool wrap = false)
        {
            var flags = TextFormatFlags.NoPadding;
            if (wrap) flags |= TextFormatFlags.WordBreak;
            var box = maxW > 0 ? new Size(maxW, int.MaxValue) : Size.Empty;
            return TextRenderer.MeasureText(text, f, box, flags);
        }
    }

    internal static class Gfx
    {
        public static GraphicsPath Round(Rectangle r, int radius)
        {
            var p = new GraphicsPath();
            int d = radius * 2;
            if (d <= 0 || r.Width <= 0 || r.Height <= 0) { p.AddRectangle(r); return p; }
            if (d > r.Width) d = r.Width;
            if (d > r.Height) d = r.Height;
            p.AddArc(r.X, r.Y, d, d, 180, 90);
            p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            p.CloseFigure();
            return p;
        }

        public static void Txt(Graphics g, string s, Font f, Color c, Rectangle box, TextFormatFlags extra = 0)
        {
            using (var b = new SolidBrush(c))
                TextRenderer.DrawText(g, s ?? "", f, box, c,
                    TextFormatFlags.NoPadding | TextFormatFlags.Left | TextFormatFlags.Top | extra);
        }
    }

    internal class RoundBtn : Button
    {
        public Color BaseColor { get; set; } = Pal.Btn;
        public Color HoverColor { get; set; } = Pal.BtnHover;
        public Color PressColor { get; set; } = Color.FromArgb(24, 28, 38);
        public Color TextColor { get; set; } = Pal.Text;
        public int Radius { get; set; } = 9;
        public bool Ghost { get; set; }

        private bool _hover, _down;
        private float _hoverK, _pressK;          // 0..1 过渡进度
        private System.Windows.Forms.Timer _anim;

        public RoundBtn()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint
                   | ControlStyles.OptimizedDoubleBuffer | ControlStyles.Opaque
                   | ControlStyles.ResizeRedraw, true);
            FlatStyle = FlatStyle.Flat;
            FlatAppearance.BorderSize = 0;
            AutoSize = false;
            Cursor = Cursors.Hand;
            TabStop = false;
            BackColor = Pal.Bg;
        }

        /// <summary>按文字实测宽度定宽（布局用同一套测量结果，不依赖控件自身 Width）。</summary>
        public void Fit(double minW = 0, double padX = 17)
        {
            var t = TextRenderer.MeasureText(Text ?? "", Font, Size.Empty, TextFormatFlags.NoPadding);
            Width = Math.Max(Math.Max(Ui.P(minW), Ui.P(88)), t.Width + Ui.P(padX * 2));
        }

        private void Animate()
        {
            if (_anim == null)
            {
                _anim = new System.Windows.Forms.Timer { Interval = 16 };
                _anim.Tick += (s, e) =>
                {
                    float ht = _hover ? 1f : 0f;
                    float pt = _down ? 1f : 0f;
                    bool moving = false;
                    if (Math.Abs(_hoverK - ht) > 0.02f) { _hoverK += (ht - _hoverK) * 0.35f; moving = true; }
                    else _hoverK = ht;
                    if (Math.Abs(_pressK - pt) > 0.05f) { _pressK += (pt - _pressK) * 0.5f; moving = true; }
                    else _pressK = pt;
                    Invalidate();
                    if (!moving) _anim.Stop();
                };
            }
            if (!_anim.Enabled) _anim.Start();
        }

        private static Color Mix(Color a, Color b, float k)
        {
            if (k <= 0f) return a;
            if (k >= 1f) return b;
            return Color.FromArgb(
                (int)(a.R + (b.R - a.R) * k),
                (int)(a.G + (b.G - a.G) * k),
                (int)(a.B + (b.B - a.B) * k));
        }

        protected override void OnMouseEnter(EventArgs e) { _hover = true; Animate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { _hover = false; _down = false; Animate(); base.OnMouseLeave(e); }
        protected override void OnMouseDown(MouseEventArgs e)
        {
            if (e.Button == MouseButtons.Left) { _down = true; Animate(); }
            base.OnMouseDown(e);
        }
        protected override void OnMouseUp(MouseEventArgs e) { _down = false; Animate(); base.OnMouseUp(e); }
        protected override void OnEnabledChanged(EventArgs e)
        {
            if (!Enabled) { _hover = _down = false; _hoverK = _pressK = 0f; }
            Invalidate(); base.OnEnabledChanged(e);
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Pal.Bg);   // 不透明底，杜绝上一帧残影

            var r = new Rectangle(0, 0, Math.Max(1, Width - 1), Math.Max(1, Height - 1));
            using (var path = Gfx.Round(r, Ui.P(Radius)))
            {
                if (Ghost)
                {
                    using (var b = new SolidBrush(Color.FromArgb((int)(12 + 20 * _hoverK + 14 * _pressK), 255, 255, 255)))
                        g.FillPath(b, path);
                    using (var pen = new Pen(Color.FromArgb((int)(55 + 45 * _hoverK), 255, 255, 255)))
                        g.DrawPath(pen, path);
                }
                else
                {
                    Color fill = Mix(BaseColor, HoverColor, _hoverK);
                    fill = Mix(fill, PressColor, _pressK);
                    using (var b = new SolidBrush(fill)) g.FillPath(b, path);
                    using (var pen = new Pen(Color.FromArgb((int)(38 + 52 * _hoverK), 255, 255, 255)))
                        g.DrawPath(pen, path);
                }
            }

            // 按下时文字与图标整体下沉 1px，观感更"实"
            int dy = (int)Math.Round(_pressK * Ui.S);
            var box = new Rectangle(Ui.P(8), dy, Math.Max(1, Width - Ui.P(16)), Height);
            TextRenderer.DrawText(g, Text ?? "", Font, box, TextColor,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter
                | TextFormatFlags.NoPadding | TextFormatFlags.EndEllipsis);
        }
    }

    internal class NavBtn : Control
    {
        public bool Active;
        public string Glyph = "";
        private bool _hover;

        public NavBtn()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer, true);
            Cursor = Cursors.Hand;
        }

        protected override void OnMouseEnter(EventArgs e) { _hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { _hover = false; Invalidate(); base.OnMouseLeave(e); }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Pal.Side);
            if (Active)
            {
                using (var path = Gfx.Round(new Rectangle(Ui.P(10), 0, Math.Max(1, Width - Ui.P(20)), Height - 1), Ui.P(8)))
                using (var b = new SolidBrush(Color.FromArgb(26, 255, 255, 255))) g.FillPath(b, path);
                using (var b = new SolidBrush(Pal.Accent)) g.FillRectangle(b, Ui.P(10), Ui.P(9), Ui.P(3), Height - Ui.P(18));
            }
            else if (_hover)
            {
                using (var path = Gfx.Round(new Rectangle(Ui.P(10), 0, Math.Max(1, Width - Ui.P(20)), Height - 1), Ui.P(8)))
                using (var b = new SolidBrush(Color.FromArgb(12, 255, 255, 255))) g.FillPath(b, path);
            }

            using (var fg = Ui.F("Segoe UI Symbol", 9.5f))
            using (var ft = Ui.F("Microsoft YaHei UI", 9.5f, Active ? FontStyle.Bold : FontStyle.Regular))
            {
                Gfx.Txt(g, Glyph, fg, Active ? Pal.Accent : Color.FromArgb(112, 120, 140),
                    new Rectangle(Ui.P(24), 0, Ui.P(22), Height), TextFormatFlags.VerticalCenter);
                Gfx.Txt(g, Text, ft, Active ? Pal.Text : Color.FromArgb(178, 186, 204),
                    new Rectangle(Ui.P(52), 0, Math.Max(1, Width - Ui.P(62)), Height), TextFormatFlags.VerticalCenter | TextFormatFlags.EndEllipsis);
            }
        }
    }

    /// <summary>纯装饰的圆角卡片容器：给需要"卡片感"的控件当底板，内部子控件自己排布。</summary>
    internal class CardPanel : Control
    {
        public CardPanel()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint
                     | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
            BackColor = Pal.Bg;
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Pal.Bg);
            var r = new Rectangle(0, 0, Math.Max(1, Width - 1), Math.Max(1, Height - 1));
            using (var path = Gfx.Round(r, Ui.P(12)))
            {
                using (var b = new SolidBrush(Pal.Card2)) g.FillPath(b, path);
                using (var pen = new Pen(Pal.Line)) g.DrawPath(pen, path);
            }
        }
    }

    internal class StatCard : Control
    {
        public string Caption = "", Value = "—", Foot = "";
        public Color AccentColor = Pal.Accent;
        private bool _hover;

        public StatCard()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer, true);
            BackColor = Pal.Bg;
        }

        protected override void OnMouseEnter(EventArgs e) { _hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { _hover = false; Invalidate(); base.OnMouseLeave(e); }

        /// <summary>内容没变就不重绘，省掉每轮刷新的渐变绘制。</summary>
        public void Update(string value, string foot, Color accent)
        {
            if (Value == value && Foot == foot && AccentColor == accent && _painted) return;
            Value = value; Foot = foot; AccentColor = accent; _painted = true; Invalidate();
        }
        private bool _painted;

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Pal.Bg);
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;
            var r = new Rectangle(0, 0, Math.Max(1, Width - 1), Math.Max(1, Height - 1));
            using (var path = Gfx.Round(r, Ui.P(12)))
            {
                using (var b = new LinearGradientBrush(r, Pal.Card, Pal.Card2, 90f)) g.FillPath(b, path);
                using (var pen = new Pen(_hover ? Color.FromArgb(120, AccentColor) : Pal.Line)) g.DrawPath(pen, path);
            }
            using (var bb = new SolidBrush(AccentColor))
            {
                g.FillRectangle(bb, new Rectangle(Ui.P(13), Ui.P(12), Ui.P(22), Math.Max(2, Ui.P(3))));
                g.FillEllipse(bb, new Rectangle(r.Right - Ui.P(22), Ui.P(12), Ui.P(7), Ui.P(7)));
            }
            using (var fCap = Ui.F("Microsoft YaHei UI", 8.5f))
            using (var fVal = Ui.F("Microsoft YaHei UI", 15f, FontStyle.Bold))
            using (var fFoot = Ui.F("Consolas", 8f))
            {
                int w = Math.Max(1, Width - Ui.P(26));
                Gfx.Txt(g, Caption, fCap, Pal.Muted, new Rectangle(Ui.P(13), Ui.P(24), w, Ui.P(18)), TextFormatFlags.EndEllipsis);
                Gfx.Txt(g, Value, fVal, Pal.Text, new Rectangle(Ui.P(12), Ui.P(44), w, Ui.P(28)), TextFormatFlags.EndEllipsis);
                Gfx.Txt(g, Foot, fFoot, Color.FromArgb(118, 126, 146), new Rectangle(Ui.P(13), Height - Ui.P(28), w, Ui.P(18)), TextFormatFlags.EndEllipsis);
            }
        }
    }

    internal class ModuleList : Control
    {
        public List<ModuleItem> Items = new List<ModuleItem>();
        public int Selected = -1;
        /// <summary>桌宠桥接的额度快照，只有 pet 那一行会用到。</summary>
        public PetQuota PetQ;
        private int _hoverRow = -1;
        private int RowH => Ui.P(28);
        private int HeadH => Ui.P(28);

        public ModuleList()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer, true);
        }

        private int RowAt(int y)
        {
            int idx = (y - HeadH) / Math.Max(1, RowH);
            return (idx < 0 || idx >= Items.Count) ? -1 : idx;
        }

        protected override void OnMouseMove(MouseEventArgs e)
        {
            int idx = RowAt(e.Y);
            if (idx != _hoverRow) { _hoverRow = idx; Invalidate(); }
            base.OnMouseMove(e);
        }
        protected override void OnMouseLeave(EventArgs e) { _hoverRow = -1; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnMouseClick(MouseEventArgs e)
        {
            int idx = RowAt(e.Y);
            if (idx >= 0) { Selected = idx; Invalidate(); }
            base.OnMouseClick(e);
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Pal.Bg);
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;
            var r = new Rectangle(0, 0, Math.Max(1, Width - 1), Math.Max(1, Height - 1));
            using (var path = Gfx.Round(r, Ui.P(12)))
            {
                using (var b = new SolidBrush(Pal.Card2)) g.FillPath(b, path);
                using (var pen = new Pen(Pal.Line)) g.DrawPath(pen, path);
            }

            // 列位置全部按宽度比例计算，窗口再窄也不会互相压字
            int xDot = Ui.P(18);
            int xName = Ui.P(34);
            int xKind = (int)(Width * 0.55);
            // 状态列留得比其它列宽：桌宠那行要在这里同时放「运行中」和一段额度
            int xState = (int)(Width * 0.66);
            int xPid = (int)(Width * 0.89);
            int wName = Math.Max(1, xKind - xName - Ui.P(10));
            int wKind = Math.Max(1, xState - xKind - Ui.P(10));
            int wState = Math.Max(1, xPid - xState - Ui.P(10));
            int wPid = Math.Max(1, Width - xPid - Ui.P(14));

            using (var fHead = Ui.F("Microsoft YaHei UI", 8f))
            using (var fRow = Ui.F("Microsoft YaHei UI", 9f))
            using (var fPid = Ui.F("Consolas", 8.5f))
            {
                Gfx.Txt(g, "组件", fHead, Pal.Muted, new Rectangle(xName, Ui.P(8), wName, Ui.P(16)), TextFormatFlags.EndEllipsis);
                Gfx.Txt(g, "类型", fHead, Pal.Muted, new Rectangle(xKind, Ui.P(8), wKind, Ui.P(16)), TextFormatFlags.EndEllipsis);
                Gfx.Txt(g, "状态", fHead, Pal.Muted, new Rectangle(xState, Ui.P(8), wState, Ui.P(16)), TextFormatFlags.EndEllipsis);
                Gfx.Txt(g, "PID", fHead, Pal.Muted, new Rectangle(xPid, Ui.P(8), wPid, Ui.P(16)), TextFormatFlags.EndEllipsis);
                using (var pen = new Pen(Pal.Line)) g.DrawLine(pen, Ui.P(12), HeadH - 1, Width - Ui.P(12), HeadH - 1);

                for (int i = 0; i < Items.Count; i++)
                {
                    var it = Items[i];
                    int y = HeadH + i * RowH;
                    if (i == Selected)
                    {
                        using (var b = new SolidBrush(Color.FromArgb(30, Pal.Accent))) g.FillRectangle(b, Ui.P(6), y + 1, Width - Ui.P(12), RowH - 2);
                        using (var b = new SolidBrush(Pal.Accent)) g.FillRectangle(b, Ui.P(6), y + Ui.P(5), Ui.P(3), RowH - Ui.P(10));
                    }
                    else if (i == _hoverRow)
                    {
                        using (var b = new SolidBrush(Color.FromArgb(14, 255, 255, 255))) g.FillRectangle(b, Ui.P(6), y + 1, Width - Ui.P(12), RowH - 2);
                    }

                    Color st = it.State == "运行中" ? Pal.Ok
                        : it.State == "无响应" ? Pal.Err
                        : it.State == "已暂停" || it.State == "启动中" ? Pal.Warn
                        : Color.FromArgb(116, 124, 144);
                    using (var dot = new SolidBrush(st))
                        g.FillEllipse(dot, new Rectangle(xDot, y + RowH / 2 - Ui.P(3), Ui.P(6), Ui.P(6)));

                    int ty = y + (RowH - Ui.P(18)) / 2;
                    Gfx.Txt(g, it.Name, fRow, Pal.Text, new Rectangle(xName, ty, wName, Ui.P(18)), TextFormatFlags.EndEllipsis);
                    Gfx.Txt(g, it.Kind, fRow, Pal.Muted, new Rectangle(xKind, ty, wKind, Ui.P(18)), TextFormatFlags.EndEllipsis);
                    Gfx.Txt(g, it.State, fRow, st, new Rectangle(xState, ty, wState, Ui.P(18)), TextFormatFlags.EndEllipsis);

                    // 桌宠那一行在状态右侧留一块固定宽度挂额度：运行中 · 5H 79% · 7D 87%
                    if (it.Key == "pet")
                    {
                        var pq = PetQ;
                        double age = pq != null ? pq.AgeNow() : -1;
                        string qt;
                        Color qc;
                        if (pq == null || !pq.Present || !pq.HasValue) { qt = "额度 —"; qc = Color.FromArgb(116, 124, 144); }
                        else if (age < 0 || age > 300)
                        {
                            qt = "停更 " + (age > 0 ? ((int)(age / 60)) + "m" : "—");
                            qc = Pal.Warn;
                        }
                        else
                        {
                            qt = pq.Text;
                            qc = (pq.Five >= 0 && pq.Five <= 15) || (pq.Weekly >= 0 && pq.Weekly <= 15) ? Pal.Err : Pal.Muted;
                        }
                        int qw = Ui.P(118);
                        Gfx.Txt(g, qt, fPid, qc,
                            new Rectangle(xState + wState - qw, ty, qw, Ui.P(18)), TextFormatFlags.Right | TextFormatFlags.EndEllipsis);
                    }
                    Gfx.Txt(g, it.Pid > 0 ? it.Pid.ToString() : "-", fPid, Pal.Muted, new Rectangle(xPid, ty, wPid, Ui.P(18)), TextFormatFlags.EndEllipsis);
                }
            }
        }
    }

    /// <summary>日程 / 待办列表：左边方框打勾（与音箱立牌同一份 todos.json），点其它位置选中待编辑。</summary>
    internal class TodoList : Control
    {
        public List<Core.TodoItem> Items = new List<Core.TodoItem>();
        public int Selected = -1;
        public event Action<Core.TodoItem> Toggle;
        public event Action<Core.TodoItem> Pick;
        private int _hoverRow = -1;

        private int RowH => Ui.P(46);
        private int HeadH => Ui.P(34);

        public TodoList()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer, true);
        }

        private int RowAt(int y)
        {
            int idx = (y - HeadH) / Math.Max(1, RowH);
            return (idx < 0 || idx >= Items.Count) ? -1 : idx;
        }

        protected override void OnMouseMove(MouseEventArgs e)
        {
            int idx = RowAt(e.Y);
            if (idx != _hoverRow) { _hoverRow = idx; Invalidate(); }
            base.OnMouseMove(e);
        }
        protected override void OnMouseLeave(EventArgs e) { _hoverRow = -1; Invalidate(); base.OnMouseLeave(e); }

        protected override void OnMouseClick(MouseEventArgs e)
        {
            int idx = RowAt(e.Y);
            if (idx >= 0)
            {
                if (e.X <= Ui.P(40)) { if (Toggle != null) Toggle(Items[idx]); }
                else { Selected = idx; if (Pick != null) Pick(Items[idx]); Invalidate(); }
            }
            base.OnMouseClick(e);
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Pal.Bg);
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;
            var r = new Rectangle(0, 0, Math.Max(1, Width - 1), Math.Max(1, Height - 1));
            using (var path = Gfx.Round(r, Ui.P(12)))
            {
                using (var b = new SolidBrush(Pal.Card2)) g.FillPath(b, path);
                using (var pen = new Pen(Pal.Line)) g.DrawPath(pen, path);
            }

            using (var fHead = Ui.F("Microsoft YaHei UI", 8f))
            using (var fHead2 = Ui.F("Microsoft YaHei UI", 8f))
            using (var fRow = Ui.F("Microsoft YaHei UI", 9.5f))
            using (var fTag = Ui.F("Microsoft YaHei UI", 7.5f))
            {
                Gfx.Txt(g, "日程 / 待办", fHead, Pal.Muted, new Rectangle(Ui.P(16), Ui.P(9), Ui.P(160), Ui.P(16)));
                string cnt = Items.Count + " 条 · 立牌显示前 " + Core.TODO_MAX_SHOW + " 条";
                Gfx.Txt(g, cnt, fHead2, Color.FromArgb(110, 118, 138), new Rectangle(Width - Ui.P(250), Ui.P(9), Ui.P(234), Ui.P(16)), TextFormatFlags.Right);
                using (var pen = new Pen(Pal.Line)) g.DrawLine(pen, Ui.P(12), HeadH - 1, Width - Ui.P(12), HeadH - 1);

                if (Items.Count == 0)
                {
                    Gfx.Txt(g, "还没有日程：右边填内容，点「添加」后立牌 1~2 秒同步。", fRow, Color.FromArgb(120, 128, 148),
                        new Rectangle(Ui.P(16), HeadH + Ui.P(16), Math.Max(1, Width - Ui.P(32)), Ui.P(22)));
                }

                for (int i = 0; i < Items.Count && HeadH + (i + 1) * RowH <= Height; i++)
                {
                    var it = Items[i];
                    int y = HeadH + i * RowH;
                    if (i == Selected)
                    {
                        using (var b = new SolidBrush(Color.FromArgb(26, Pal.Accent))) g.FillRectangle(b, Ui.P(6), y + 1, Width - Ui.P(12), RowH - 2);
                        using (var b = new SolidBrush(Pal.Accent)) g.FillRectangle(b, Ui.P(6), y + Ui.P(8), Ui.P(3), RowH - Ui.P(16));
                    }
                    else if (i == _hoverRow)
                    {
                        using (var b = new SolidBrush(Color.FromArgb(12, 255, 255, 255))) g.FillRectangle(b, Ui.P(6), y + 1, Width - Ui.P(12), RowH - 2);
                    }

                    var box = new Rectangle(Ui.P(18), y + RowH / 2 - Ui.P(8), Ui.P(16), Ui.P(16));
                    using (var pen = new Pen(it.Done ? Pal.Ok : Color.FromArgb(96, 104, 124)))
                    using (var p2 = Gfx.Round(box, Ui.P(4)))
                        g.DrawPath(pen, p2);
                    if (it.Done)
                    {
                        using (var pen = new Pen(Pal.Ok, Math.Max(1.4f, Ui.S * 1.4f)))
                        {
                            g.DrawLine(pen, box.X + Ui.P(3), box.Y + Ui.P(8), box.X + Ui.P(7), box.Y + Ui.P(12));
                            g.DrawLine(pen, box.X + Ui.P(7), box.Y + Ui.P(12), box.X + Ui.P(13), box.Y + Ui.P(4));
                        }
                    }

                    int tagW = Math.Max(Ui.P(52), TextRenderer.MeasureText(it.Tag, fTag, Size.Empty, TextFormatFlags.NoPadding).Width + Ui.P(16));
                    int textX = Ui.P(44);
                    int textW = Math.Max(Ui.P(60), Width - textX - tagW - Ui.P(24));
                    var tc = it.Done ? Color.FromArgb(120, 128, 148) : Pal.Text;
                    Gfx.Txt(g, it.Text, fRow, tc, new Rectangle(textX, y + (RowH - Ui.P(20)) / 2, textW, Ui.P(20)), TextFormatFlags.EndEllipsis);

                    var chip = new Rectangle(Width - tagW - Ui.P(14), y + RowH / 2 - Ui.P(11), tagW, Ui.P(22));
                    using (var p3 = Gfx.Round(chip, Ui.P(11)))
                    using (var b = new SolidBrush(Color.FromArgb(22, 255, 255, 255))) g.FillPath(b, p3);
                    Gfx.Txt(g, it.Tag, fTag, Color.FromArgb(166, 174, 194), chip, TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
                }
            }
        }
    }

    internal class InfoBox : Control
    {        public List<string> Lines = new List<string>();
        public InfoBox() { SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer, true); }

        public void SetLines(List<string> l)
        {
            if (l == null || (Lines.Count == l.Count && Lines.SequenceEqual(l))) return;
            Lines = l; Invalidate();
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Pal.Bg);
            var r = new Rectangle(0, 0, Math.Max(1, Width - 1), Math.Max(1, Height - 1));
            using (var path = Gfx.Round(r, Ui.P(12)))
            {
                using (var b = new SolidBrush(Pal.Card2)) g.FillPath(b, path);
                using (var pen = new Pen(Pal.Line)) g.DrawPath(pen, path);
            }
            using (var f = Ui.F("Consolas", 8.5f))
            {
                int y = Ui.P(10);
                foreach (var l in Lines)
                {
                    if (y + Ui.P(16) > Height) break;
                    Color c = l.StartsWith("✘") || l.StartsWith("● 异常") ? Pal.Err
                            : l.StartsWith("✔") || l.StartsWith("● 正常") ? Pal.Ok
                            : Color.FromArgb(170, 178, 196);
                    Gfx.Txt(g, l, f, c, new Rectangle(Ui.P(12), y, Math.Max(1, Width - Ui.P(24)), Ui.P(16)), TextFormatFlags.EndEllipsis);
                    y += Ui.P(17);
                }
            }
        }
    }

    /// <summary>自检结果卡：标题 + 一句结论（按通过/警告/失败变色）+ 几行关键值，三张并排显示。</summary>
    internal class CheckCard : Control
    {
        public string Title = "";
        public string State = "未跑";
        public Color StateColor = Pal.Muted;
        public List<string> Lines = new List<string>();

        public CheckCard()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer, true);
            BackColor = Pal.Bg;
        }

        /// <summary>内容没变就不重绘，自检跑完只刷一次。</summary>
        public void Set(string state, Color color, params string[] lines)
        {
            var next = new List<string>(lines ?? new string[0]);
            if (State == state && StateColor == color && Lines.SequenceEqual(next)) return;
            State = state; StateColor = color; Lines = next; Invalidate();
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Pal.Bg);
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;
            var r = new Rectangle(0, 0, Math.Max(1, Width - 1), Math.Max(1, Height - 1));
            using (var path = Gfx.Round(r, Ui.P(12)))
            {
                using (var b = new LinearGradientBrush(r, Pal.Card, Pal.Card2, 90f)) g.FillPath(b, path);
                using (var pen = new Pen(Pal.Line)) g.DrawPath(pen, path);
            }
            using (var bb = new SolidBrush(StateColor))
                g.FillRectangle(bb, new Rectangle(Ui.P(13), Ui.P(12), Ui.P(22), Math.Max(2, Ui.P(3))));

            int w = Math.Max(1, Width - Ui.P(26));
            using (var fCap = Ui.F("Microsoft YaHei UI", 8.5f))
            using (var fVal = Ui.F("Microsoft YaHei UI", 12.5f, FontStyle.Bold))
            using (var fLine = Ui.F("Consolas", 8f))
            {
                Gfx.Txt(g, Title, fCap, Pal.Muted, new Rectangle(Ui.P(13), Ui.P(22), w, Ui.P(16)), TextFormatFlags.EndEllipsis);
                Gfx.Txt(g, State, fVal, StateColor, new Rectangle(Ui.P(12), Ui.P(42), w, Ui.P(26)), TextFormatFlags.EndEllipsis);
                int y = Ui.P(70);
                foreach (var l in Lines)
                {
                    if (y + Ui.P(14) > Height) break;
                    Gfx.Txt(g, l, fLine, Color.FromArgb(140, 149, 168), new Rectangle(Ui.P(13), y, w, Ui.P(14)), TextFormatFlags.EndEllipsis);
                    y += Ui.P(15);
                }
            }
        }
    }

    /// <summary>语音口令速查表：分组的“口令 → 说明”两列表，按宽度比例排版，可滚轮滚动。</summary>
    internal class CheatPanel : Control
    {
        public class Item { public string Group, Phrase, Desc; }
        public List<Item> Items = new List<Item>();
        private int _scroll;

        public CheatPanel()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer, true);
        }

        private int RowH => Ui.P(22);
        private int GroupH => Ui.P(26);

        protected override void OnMouseWheel(MouseEventArgs e)
        {
            int max = Math.Max(0, ContentHeight - (Height - Ui.P(8)));
            _scroll = Math.Max(0, Math.Min(max, _scroll - e.Delta / 3));
            Invalidate();
            base.OnMouseWheel(e);
        }

        public int ContentHeight
        {
            get
            {
                int h = Ui.P(10);
                string last = null;
                foreach (var it in Items)
                {
                    if (it.Group != last) { h += GroupH; last = it.Group; }
                    h += RowH;
                }
                return h + Ui.P(10);
            }
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Pal.Bg);
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;
            var r = new Rectangle(0, 0, Math.Max(1, Width - 1), Math.Max(1, Height - 1));
            using (var path = Gfx.Round(r, Ui.P(12)))
            {
                using (var b = new SolidBrush(Pal.Card2)) g.FillPath(b, path);
                using (var pen = new Pen(Pal.Line)) g.DrawPath(pen, path);
            }

            int xPhrase = Ui.P(16);
            int xDesc = (int)(Width * 0.46);
            int wPhrase = Math.Max(1, xDesc - xPhrase - Ui.P(12));
            int wDesc = Math.Max(1, Width - xDesc - Ui.P(16));

            g.SetClip(new Rectangle(Ui.P(2), Ui.P(2), Math.Max(1, Width - Ui.P(4)), Math.Max(1, Height - Ui.P(4))));
            int y = Ui.P(10) - _scroll;
            string last = null;
            using (var fG = Ui.F("Microsoft YaHei UI", 8.5f, FontStyle.Bold))
            using (var fP = Ui.F("Microsoft YaHei UI", 9f))
            using (var fD = Ui.F("Microsoft YaHei UI", 8.5f))
            {
                foreach (var it in Items)
                {
                    if (it.Group != last)
                    {
                        last = it.Group;
                        if (y + GroupH > 0)
                        {
                            using (var b = new SolidBrush(Pal.Accent)) g.FillRectangle(b, xPhrase, y + Ui.P(9), Ui.P(3), Ui.P(12));
                            Gfx.Txt(g, it.Group, fG, Color.FromArgb(150, 158, 178), new Rectangle(xPhrase + Ui.P(10), y + Ui.P(6), Math.Max(1, Width - Ui.P(40)), Ui.P(18)));
                        }
                        y += GroupH;
                    }
                    if (y + RowH > 0 && y < Height)
                    {
                        Gfx.Txt(g, it.Phrase, fP, Pal.Text, new Rectangle(xPhrase, y + Ui.P(2), wPhrase, Ui.P(18)), TextFormatFlags.EndEllipsis);
                        Gfx.Txt(g, it.Desc, fD, Color.FromArgb(168, 176, 196), new Rectangle(xDesc, y + Ui.P(3), wDesc, Ui.P(18)), TextFormatFlags.EndEllipsis);
                    }
                    y += RowH;
                }
            }
            g.ResetClip();

            if (ContentHeight > Height)
            {
                int trackH = Height - Ui.P(12);
                int thumbH = Math.Max(Ui.P(24), trackH * Height / Math.Max(1, ContentHeight));
                int max = Math.Max(1, ContentHeight - Height);
                int top = Ui.P(6) + (trackH - thumbH) * Math.Min(max, _scroll) / max;
                using (var b = new SolidBrush(Color.FromArgb(60, 255, 255, 255)))
                    g.FillRectangle(b, new Rectangle(Width - Ui.P(7), top, Ui.P(3), thumbH));
            }
        }
    }

    internal class MainForm : Form
    {
        private const int BW = 1100;
        private const int BH = 680;
        private const int TOP = 56;
        private const int SIDE = 168;
        private const int PAD = 20;      // 内容区左右边距
        private const int GAP = 16;      // 同一区块内的元素间距
        private const int SEC = 18;      // 区块之间（含区块标题）的间距
        private const int ROWH = 40;     // 按钮行统一高度
        private const int CARDH = 104;   // 状态卡统一高度

        private readonly List<Control> pages = new List<Control>();
        private readonly List<NavBtn> navs = new List<NavBtn>();
        private readonly List<string> buffer = new List<string>();

        private StatCard[] cards = new StatCard[4];
        private StatCard[] vcards = new StatCard[3];
        private ModuleList list;
        private TextBox logBox;
        private Label miniLog;
        private CheckBox guard;
        private Label hbHint;
        private CheckBox cbAuto;
        private Label autoHint;
        private CheckBox notify;
        private Label pillText;
        private Panel pill;
        private InfoBox info;
        private InfoBox info2;
        private CheatPanel cheat;
        private TodoList todoList;
        private TextBox todoText, todoTag;
        private Label agendaHint;
        private string editingId;
        private string todoSig;

        // 关于页：自检三张卡 + 更新状态条
        private CheckCard ccLayout, ccNet, ccPath, ccUpd;
        private RoundBtn updIgnoreBtn;
        private Core.UpdateResult lastUpd;
        private bool selfChecking;

        private System.Windows.Forms.Timer timer, guardTimer, refit;
        private bool busy;
        private bool syncing;
        private bool refreshing;
        private int page;
        private int pendingPage = -1;
        private int builtW;
        /// <summary>自检用：强制缩放（0 表示按系统 DPI 自适应）。</summary>
        public static float ForceScale = 0f;

        public MainForm()
        {
            Text = "LX04 控制中心";
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.CenterScreen;
            AutoScaleMode = AutoScaleMode.None;
            ClientSize = new Size(BW, BH);
            BackColor = Pal.Bg;
            DoubleBuffered = true;
            Opacity = 0;
            Font = Ui.F("Microsoft YaHei UI", 9f);
            KeyPreview = true;
            KeyDown += (s, e) => { if (e.KeyCode == Keys.Escape) Close(); };

            timer = new System.Windows.Forms.Timer { Interval = 3000 };
            timer.Tick += (s, e) => RequestRefresh();
            timer.Start();

            guardTimer = new System.Windows.Forms.Timer { Interval = 10000 };
            guardTimer.Tick += GuardTick;
            guardTimer.Start();

            refit = new System.Windows.Forms.Timer { Interval = 140 };
            refit.Tick += (s, e) => { refit.Stop(); EnsureScale(); };

            Shown += (s, e) =>
            {
                ApplyRealSize();
                Build();
                Switch(pendingPage >= 0 ? pendingPage : page);
                Opacity = 1;
                RequestRefresh();
                Log("就绪。左侧切页；「语音控制」页可查口令、开关功能。");
                bool diyReady = Paths.DiyReady;
                foreach (var n in Paths.Notes) Log(n);
                if (diyReady) Log("adb：" + Paths.Adb);
                else
                {
                    Log("✘ 项目目录不可用，桥接脚本会启动失败 —— 用「更多 ▾ → 定位项目目录」重新指定一次即可。");
                    BeginInvoke(new Action(() =>
                    {
                        if (MessageBox.Show("没找到 AURA 项目目录（缺 Start-LX04All.ps1）。\n\n现在手动指定一次？指定后会记住，以后搬到哪个盘都能认。",
                                "LX04 控制中心", MessageBoxButtons.YesNo, MessageBoxIcon.Warning) == DialogResult.Yes)
                            PickProjectRoot();
                    }));
                }
            };
            Resize += (s, e) => { if (IsHandleCreated && WindowState == FormWindowState.Normal) refit.Start(); };
            DpiChanged += OnDpiChanged;
        }

        /// <summary>把窗口拉到设计尺寸 × 缩放，并在当前屏工作区居中；缩放来自系统 DPI，也允许外部强制（自检用）。</summary>
        private void ApplyRealSize()
        {
            float dpi = DeviceDpi / 96f;
            var wa = Screen.FromHandle(Handle).WorkingArea;
            float fit = Math.Min(1f, Math.Min((wa.Width - 48f) / (BW * dpi), (wa.Height - 48f) / (BH * dpi)));
            float target = ForceScale > 0 ? ForceScale : Math.Max(0.6f, dpi * fit);
            int w = (int)Math.Round(BW * target), h = (int)Math.Round(BH * target);
            int x = wa.Left + Math.Max(0, (wa.Width - w) / 2);
            int y = wa.Top + Math.Max(0, (wa.Height - h) / 2);
            // 关键：位置也要按真实像素算，否则 200% 缩放下 WinForms 会用逻辑尺寸居中，窗口被推出屏幕右边
            Native.SetWindowPos(Handle, IntPtr.Zero, x, y, w, h, Native.SWP_NOZORDER | Native.SWP_NOACTIVATE);
            float s = ClientSize.Width / (float)BW;
            if (s < 0.2f || s > 8f) s = target;
            Ui.S = s;
        }

        /// <summary>窗口被拖到另一块不同缩放的屏上时，按新屏 DPI 重新定尺并重建界面。</summary>
        private void OnDpiChanged(object sender, DpiChangedEventArgs e)
        {
            ApplyRealSize();
            Build();
            Switch(page);
            RequestRefresh();
            Log("已适配新屏幕 DPI：" + (DeviceDpi * 100 / 96) + "%");
        }

        private void EnsureScale()
        {
            float s = ClientSize.Width / (float)BW;
            float sh = ClientSize.Height / (float)BH;
            s = Math.Min(s, sh);
            if (s < 0.4f || s > 8f) return;
            if (Math.Abs(s - Ui.S) > 0.02f) { Ui.S = s; Build(); Switch(page); RequestRefresh(); }
        }

        // ---------------- 构建 ----------------
        private void Build()
        {
            SuspendLayout();
            foreach (Control c in Controls.Cast<Control>().ToArray()) { Controls.Remove(c); c.Dispose(); }
            cards = new StatCard[4];
            vcards = new StatCard[3];
            navs.Clear();
            pages.Clear();

            BuildTop();
            BuildSide();
            BuildPages();
            try { using (var p = Gfx.Round(new Rectangle(0, 0, Width, Height), Ui.P(16))) Region = new Region(p); } catch { }

            builtW = ClientSize.Width;
            ResumeLayout();
            RepaintAll();
        }

        /// <summary>整窗 + 全部子窗口立刻重画（含擦除）。重建/切页后必须调用，否则旧像素残留成"重影"。</summary>
        private void RepaintAll()
        {
            if (!IsHandleCreated) return;
            Native.RedrawWindow(Handle, IntPtr.Zero, IntPtr.Zero,
                Native.RDW_INVALIDATE | Native.RDW_ERASE | Native.RDW_ALLCHILDREN | Native.RDW_UPDATENOW);
        }

        private void BuildTop()
        {
            var top = new Panel { Location = new Point(0, 0), Size = new Size(ClientSize.Width, Ui.P(TOP)), BackColor = Pal.Bg };
            top.MouseDown += (s, e) => { if (e.Button == MouseButtons.Left) { Native.ReleaseCapture(); Native.SendMessage(Handle, 0xA1, 0x2, 0); } };
            Controls.Add(top);

            var logo = new Panel { Location = Ui.Pt(18, 14), Size = Ui.Sz(28, 28), BackColor = Pal.Accent };
            logo.Paint += (s, e) =>
            {
                var g = e.Graphics; g.SmoothingMode = SmoothingMode.AntiAlias;
                using (var b = new LinearGradientBrush(logo.ClientRectangle, Pal.Accent, Pal.Accent2, 45f))
                using (var path = Gfx.Round(new Rectangle(0, 0, logo.Width - 1, logo.Height - 1), Ui.P(8)))
                    g.FillPath(b, path);
                using (var f = Ui.F("Segoe UI", 11f, FontStyle.Bold))
                    TextRenderer.DrawText(g, "L", f, logo.ClientRectangle, Color.White,
                        TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
            };
            top.Controls.Add(logo);

            top.Controls.Add(new Label { Text = "LX04 控制中心", ForeColor = Pal.Text, AutoSize = true, Location = Ui.Pt(54, 8), Font = Ui.F("Microsoft YaHei UI", 11f, FontStyle.Bold) });
            top.Controls.Add(new Label { Text = "桥接 · 守护 · SSH · 语音", ForeColor = Color.FromArgb(104, 112, 132), AutoSize = true, Location = Ui.Pt(54, 31), Font = Ui.F("Microsoft YaHei UI", 7.5f) });

            string sample = "● 桥接未连接";
            var fPill = Ui.F("Microsoft YaHei UI", 8.5f);
            int pillW = TextRenderer.MeasureText(sample, fPill, Size.Empty, TextFormatFlags.NoPadding).Width + Ui.P(26);
            int rightEdge = ClientSize.Width - Ui.P(16);

            var cl = new RoundBtn { Text = "✕", Size = Ui.Sz(32, 26), Radius = 7, BaseColor = Pal.Card, HoverColor = Color.FromArgb(180, 40, 50), Font = Ui.F("Segoe UI", 8f) };
            cl.Location = new Point(rightEdge - cl.Width, Ui.P(15));
            cl.Click += (s, e) => Close();
            top.Controls.Add(cl);

            var mn = new RoundBtn { Text = "—", Size = Ui.Sz(32, 26), Radius = 7, BaseColor = Pal.Card, HoverColor = Pal.BtnHover, Font = Ui.F("Segoe UI", 9f) };
            mn.Location = new Point(cl.Left - Ui.P(8) - mn.Width, Ui.P(15));
            mn.Click += (s, e) => WindowState = FormWindowState.Minimized;
            top.Controls.Add(mn);

            pill = new Panel { Location = new Point(mn.Left - Ui.P(15) - pillW, Ui.P(14)), Size = new Size(pillW, Ui.P(28)), BackColor = Pal.Card, Cursor = Cursors.Hand };
            pill.Click += (s, e) => Switch(1);
            pill.Paint += (s, e) =>
            {
                var g = e.Graphics; g.SmoothingMode = SmoothingMode.AntiAlias;
                using (var path = Gfx.Round(new Rectangle(0, 0, pill.Width - 1, pill.Height - 1), Ui.P(14)))
                {
                    using (var b = new SolidBrush(Pal.Card)) g.FillPath(b, path);
                    using (var pen = new Pen(Pal.Line)) g.DrawPath(pen, path);
                }
            };
            top.Controls.Add(pill);

            pillText = new Label
            {
                Text = "● 检测中",
                ForeColor = Pal.Muted,
                AutoSize = false,
                Dock = DockStyle.Fill,
                TextAlign = ContentAlignment.MiddleCenter,
                Font = fPill,
                BackColor = Pal.Card
            };
            pillText.Click += (s, e) => Switch(1);
            pill.Controls.Add(pillText);
        }

        private void BuildSide()
        {
            var side = new Panel { Location = new Point(0, Ui.P(TOP)), Size = new Size(Ui.P(SIDE), ClientSize.Height - Ui.P(TOP)), BackColor = Pal.Side };
            side.Paint += (s, e) => { using (var p = new Pen(Pal.Line)) e.Graphics.DrawLine(p, side.Width - 1, 0, side.Width - 1, side.Height); };
            Controls.Add(side);

            string[] names = { "总览", "连接", "后台组件", "运行日志", "语音控制", "日程编辑", "关于" };
            string[] glyphs = { "◈", "⇄", "▤", "▣", "✦", "▦", "ⓘ" };
            for (int i = 0; i < names.Length; i++)
            {
                var n = new NavBtn { Text = names[i], Glyph = glyphs[i], Location = Ui.Pt(8, 14 + i * 42), Size = Ui.Sz(SIDE - 16, 38), Font = Ui.F("Microsoft YaHei UI", 9.5f) };
                int idx = i;
                n.Click += (s, e) => Switch(idx);
                navs.Add(n);
                side.Controls.Add(n);
            }

            string buildTag = BuildTagShort();
            var ver = new Label { Text = buildTag, ForeColor = Color.FromArgb(78, 86, 104), BackColor = Pal.Side, AutoSize = true, Font = Ui.F("Consolas", 7.5f) };
            ver.Location = new Point(Ui.P(14), side.Height - Ui.P(26));
            side.Controls.Add(ver);
        }

        private Panel NewPage(int index)
        {
            var p = new Panel
            {
                Location = new Point(Ui.P(SIDE), Ui.P(TOP)),
                Size = new Size(ClientSize.Width - Ui.P(SIDE), ClientSize.Height - Ui.P(TOP)),
                BackColor = Pal.Bg,
                AutoScroll = index != 3
            };
            pages.Add(p);
            Controls.Add(p);
            try
            {
                typeof(Control).GetProperty("DoubleBuffered",
                    System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic)
                    .SetValue(p, true, null);
            }
            catch { }
            return p;
        }

        private void BuildPages()
        {
            int cw = ContentWidth();
            BuildOverview(NewPage(0), cw);
            BuildConnect(NewPage(1), cw);
            BuildModules(NewPage(2), cw);
            BuildLog(NewPage(3), cw);
            BuildVoice(NewPage(4), cw);
            BuildAgenda(NewPage(5), cw);
            BuildAbout(NewPage(6), cw);
        }

        /// <summary>竖向滚动条实际占的宽度（随 DPI 变化，不能写死 6）。</summary>
        private int ScrollReserve => Math.Max(Ui.P(16), SystemInformation.VerticalScrollBarWidth);

        private int ContentWidth()
        {
            int w = ClientSize.Width - Ui.P(SIDE);
            return Math.Max(Ui.P(320), w - Ui.P(PAD) * 2 - ScrollReserve);
        }

        /// <summary>把内容宽度等分成 n 块，除不尽的像素补给最后一块 —— 右边缘正好压住内容区右边线。</summary>
        private static int[] SplitRow(int total, int n, int gap)
        {
            int w = Math.Max(1, (total - gap * (n - 1)) / n);
            var ws = new int[n];
            for (int i = 0; i < n - 1; i++) ws[i] = w;
            ws[n - 1] = Math.Max(1, total - gap * (n - 1) - w * (n - 1));
            return ws;
        }

        private int Section(Control parent, int x, int y, string text)
        {
            var lb = new Label
            {
                Text = text,
                ForeColor = Color.FromArgb(112, 120, 140),
                AutoSize = true,
                Location = new Point(x, y),
                Font = Ui.F("Microsoft YaHei UI", 8.5f, FontStyle.Bold)
            };
            parent.Controls.Add(lb);
            return y + lb.Height + Ui.P(6);
        }

        /// <summary>把按钮排成一行；放不下就自动换行，永不叠字。</summary>
        private int Row(Control parent, int x, int y, int right, int h, params Control[] items)
        {
            int gap = Ui.P(12);
            int cx = x, cy = y;
            foreach (var c in items)
            {
                c.Height = h;
                if (c.Width < Ui.P(40)) c.Width = Ui.P(88);
                if (cx > x && cx + c.Width > right) { cx = x; cy += h + gap; }
                c.Location = new Point(cx, cy);
                parent.Controls.Add(c);
                cx += c.Width + gap;
            }
            return cy + h;
        }

        private Label Block(Control parent, int x, int y, int w, string text, Color c, float pt, FontStyle fs = FontStyle.Regular)
        {
            var f = Ui.F("Microsoft YaHei UI", pt, fs);
            var sz = TextRenderer.MeasureText(text, f, new Size(w, int.MaxValue), TextFormatFlags.WordBreak | TextFormatFlags.NoPadding);
            var lb = new Label
            {
                Text = text,
                Location = new Point(x, y),
                Size = new Size(w, sz.Height + Ui.P(4)),
                ForeColor = c,
                BackColor = Pal.Bg,
                Font = f,
                AutoSize = false
            };
            parent.Controls.Add(lb);
            return lb;
        }

        private RoundBtn Btn(string text, Color bg, Color fg, Action act, bool ghost = false, double minW = 0, float pt = 9.5f)
        {
            var f = Ui.F("Microsoft YaHei UI", pt);
            int tw = TextRenderer.MeasureText(text, f, Size.Empty, TextFormatFlags.NoPadding).Width;
            var b = new RoundBtn { Text = text, BaseColor = bg, TextColor = fg, Ghost = ghost, Font = f };
            // act 为 null 表示按钮的动作由调用方自己挂（例如「更多」弹菜单），这里不绑空处理器
            if (act != null) b.Click += (s, e) => { if (!busy) act(); };
            // 宽度用这里的测量值直接落定，不经过控件状态，避免 0 宽导致下一个控件压上来
            b.Width = Math.Max(Math.Max(Ui.P(minW), Ui.P(88)), tw + Ui.P(34));
            return b;
        }

        // ---------------- 总览 ----------------
        private void BuildOverview(Panel pg, int cw)
        {
            int pad = Ui.P(PAD), y = Ui.P(16);
            int gap = Ui.P(12);
            var cardW = SplitRow(cw, 4, gap);
            string[] caps = { "设备链路", "桥接隧道", "仪表盘服务", "SSH 通道" };
            Color[] cols = { Pal.Accent2, Pal.Accent, Pal.Violet, Pal.Ok };
            int cx = pad;
            for (int i = 0; i < 4; i++)
            {
                cards[i] = new StatCard
                {
                    Caption = caps[i],
                    AccentColor = cols[i],
                    Location = new Point(cx, y),
                    Size = new Size(cardW[i], Ui.P(CARDH)),
                    Value = "—"
                };
                pg.Controls.Add(cards[i]);
                cx += cardW[i] + gap;
            }
            y += Ui.P(CARDH) + Ui.P(SEC);

            y = Section(pg, pad, y, "快捷操作");
            var b1 = Btn("一键重连", Pal.Accent, Color.White, () => RunOp("一键重连", () => Core.Reconnect()), false, 0);
            b1.HoverColor = Color.FromArgb(77, 145, 248);
            var b2 = Btn("SSH 终端", Color.FromArgb(16, 122, 87), Color.White, () =>
            {
                var err = Core.OpenSsh();
                Log(err ?? "SSH 窗口已打开（端口 " + Core.SSH_PORT + "）");
            });
            b2.HoverColor = Color.FromArgb(22, 140, 100);
            var b3 = Btn("打开网页", Pal.Btn, Pal.Text, () =>
            {
                if (!Core.PortListening(Core.DD_PORT))
                {
                    Log("✘ 仪表盘服务没在 " + Core.DD_PORT + " 监听，先点「重启 DroidDeck」再打开");
                    return;
                }
                Process.Start("http://127.0.0.1:" + Core.DD_PORT + "/");
            }, true);
            var b4 = Btn("一键收尾", Color.FromArgb(127, 29, 29), Color.White, () => RunOp("一键收尾", () =>
            {
                if (MessageBox.Show("停止全部后台组件、清空 reverse / SSH 隧道并关闭 adb 服务？\r\n\r\n适合关电脑前使用，下次要用请点「启动全部」或「一键重连」。",
                        "一键收尾", MessageBoxButtons.YesNo, MessageBoxIcon.Warning) != DialogResult.Yes)
                    return new List<string> { "已取消收尾" };
                return Core.Shutdown();
            }));
            b4.HoverColor = Color.FromArgb(165, 38, 38);
            y = Row(pg, pad, y, pad + cw, Ui.P(ROWH), b1, b2, b3, b4) + Ui.P(SEC);

            info = new InfoBox { Location = new Point(pad, y), Size = new Size(cw, Ui.P(160)) };
            pg.Controls.Add(info);
            y += Ui.P(160) + Ui.P(SEC);

            y = Section(pg, pad, y, "最近日志");
            int rest = Math.Max(Ui.P(90), pg.Height - y - Ui.P(GAP));
            miniLog = new Label
            {
                ForeColor = Color.FromArgb(150, 158, 176),
                Location = new Point(pad, y),
                Size = new Size(cw, rest),
                Font = Ui.F("Consolas", 8f),
                AutoSize = false
            };
            pg.Controls.Add(miniLog);
            pg.AutoScrollMinSize = new Size(0, y + rest + Ui.P(GAP));
        }

        // ---------------- 连接 ----------------
        private void BuildConnect(Panel pg, int cw)
        {
            int pad = Ui.P(PAD), y = Ui.P(16);

            // 顺序：先看链路诊断，再动按钮，最后才是排查提示
            info2 = new InfoBox { Location = new Point(pad, y), Size = new Size(cw, Ui.P(160)) };
            pg.Controls.Add(info2);
            y += Ui.P(160) + Ui.P(SEC);

            y = Section(pg, pad, y, "主操作");
            // 「一键重连」只在总览出现（整套恢复）；这里放两个更细的动作，避免同一个按钮出现在两页
            y = Row(pg, pad, y, pad + cw, Ui.P(ROWH),
                Btn("重建隧道", Pal.Accent, Color.White, () => RunOp("重建隧道", () => Core.EnsureReverse()), false, 0),
                Btn("断开桥接", Color.FromArgb(120, 53, 15), Color.White, () => RunOp("断开桥接", () => Core.DisconnectBridge()))) + Ui.P(SEC);

            y = Section(pg, pad, y, "服务维护");
            var more = Btn("更多 ▾", Pal.Btn, Pal.Text, null, true);
            var menu = DarkMenu();
            menu.Items.Add("仅补 SSH 隧道（音乐/天气/监控）", null, (s, e) => RunOp("补 SSH 隧道", () => Core.EnsureSshForward()));
            menu.Items.Add("打开音乐副屏", null, (s, e) => RunOp("音乐副屏", () =>
            {
                var musicPs1 = Paths.InDiy("Start-LX04Music.ps1");
                if (!System.IO.File.Exists(musicPs1)) return new List<string> { "✘ 找不到 " + musicPs1 };
                var r = Core.Run("powershell", "-NoProfile -ExecutionPolicy Bypass -File \"" + musicPs1 + "\"", 60000, Paths.DiyRoot);
                return new List<string> { r.code == 0 ? "✔ 音乐副屏已启动" : "✘ 启动失败：" + r.output.Trim() };
            }));
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add("打开项目目录", null, (s, e) => OpenProjectFolder());
            menu.Items.Add("定位项目目录…", null, (s, e) => PickProjectRoot());
            more.Click += (s, e) => menu.Show(more, new Point(0, more.Height + Ui.P(4)));

            y = Row(pg, pad, y, pad + cw, Ui.P(ROWH),
                Btn("重启 ADB", Pal.Btn, Pal.Text, () => RunOp("重启 ADB", () => Core.RestartAdb())),
                Btn("重启 DroidDeck", Pal.Btn, Pal.Text, () => RunOp("重启 DroidDeck", () => Core.RestartDeck())),
                Btn("重启设备端 App", Pal.Btn, Pal.Text, () => RunOp("重启 Deck App", () => Core.RestartDeckApp())),
                more) + Ui.P(SEC);

            var tip = Block(pg, pad, y, cw,
                "连不上按顺序试：重建隧道 → 重启设备端 App → 重启 DroidDeck → 重启 ADB。\r\n" +
                "想一次做完四步，回总览点「一键重连」；隧道丢失多半是 adb 重启 / USB 重插 / 设备重启清掉的。",
                Pal.Muted, 8.5f);
            pg.AutoScrollMinSize = new Size(0, tip.Bottom + Ui.P(GAP));
        }

        // ---------------- 关于 ----------------
        private void BuildAbout(Panel pg, int cw)
        {
            int pad = Ui.P(PAD), y = Ui.P(16);
            const string HOME = "https://github.com/Freesol916";
            const string REPO = "https://github.com/Freesol916/lx04-aura";
            const string REL = "https://github.com/Freesol916/lx04-aura/releases";

            // 头部：图标 + 名称 + 一句话定位
            var logo = new Panel { Location = new Point(pad, y), Size = Ui.Sz(52, 52), BackColor = Pal.Accent };
            logo.Paint += (s, e) =>
            {
                var g = e.Graphics; g.SmoothingMode = SmoothingMode.AntiAlias;
                using (var b = new LinearGradientBrush(logo.ClientRectangle, Pal.Accent, Pal.Accent2, 45f))
                using (var path = Gfx.Round(new Rectangle(0, 0, logo.Width - 1, logo.Height - 1), Ui.P(12)))
                    g.FillPath(b, path);
                using (var f = Ui.F("Segoe UI", 20f, FontStyle.Bold))
                    TextRenderer.DrawText(g, "L", f, logo.ClientRectangle, Color.White,
                        TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
            };
            pg.Controls.Add(logo);

            int tx = pad + logo.Width + Ui.P(16);
            pg.Controls.Add(new Label
            {
                Text = "LX04 控制中心",
                ForeColor = Pal.Text,
                BackColor = Pal.Bg,
                AutoSize = true,
                Location = new Point(tx, y),
                Font = Ui.F("Microsoft YaHei UI", 15f, FontStyle.Bold)
            });
            int tagW = Math.Max(Ui.P(200), cw - (tx - pad));
            Block(pg, tx, y + Ui.P(30), tagW,
                "把小爱触屏音箱（LX04）当电脑的副屏用：桥接、守护、SSH、语音、日程，一个窗口管完。",
                Color.FromArgb(150, 158, 178), 9f);
            Block(pg, tx, y + Ui.P(54), tagW, BuildTag() + "  ·  MIT 开源  ·  作者 Freesol916",
                Color.FromArgb(110, 118, 138), 8.5f);
            y += Ui.P(52) + Ui.P(GAP) + Ui.P(SEC);

            // 自检与更新：三张自检卡 + 一张更新卡，四个动作一条按钮行，结果并排
            y = Section(pg, pad, y, "自检与更新");
            updIgnoreBtn = Btn("忽略此版本", Pal.Btn, Pal.Text, ToggleIgnoreUpdate, false);
            updIgnoreBtn.Visible = false;
            y = Row(pg, pad, y, pad + cw, Ui.P(ROWH),
                Btn("跑一轮自检", Pal.Accent, Color.White, RunSelfCheck, true),
                Btn("检查更新", Pal.Accent, Color.White, RunUpdateCheck, true),
                Btn("导出诊断包", Pal.Btn, Pal.Text, ExportDiag, true),
                updIgnoreBtn) + Ui.P(10);
            var ccW = SplitRow(cw, 4, Ui.P(12));
            int ccx = pad;
            string[] ccTitles = { "版式", "链路", "路径", "更新" };
            string[] ccHints = { "控件有没有越界或重叠", "设备 / reverse / SSH 通道", "项目根与 adb 怎么找到的", "比对 GitHub 最新 Release" };
            var ccArr = new CheckCard[4];
            for (int i = 0; i < 4; i++)
            {
                var c = new CheckCard { Title = ccTitles[i], Location = new Point(ccx, y), Size = new Size(ccW[i], Ui.P(104)), State = "未跑" };
                c.Lines.Add(ccHints[i]);
                pg.Controls.Add(c);
                ccArr[i] = c;
                ccx += ccW[i] + Ui.P(12);
            }
            ccLayout = ccArr[0]; ccNet = ccArr[1]; ccPath = ccArr[2]; ccUpd = ccArr[3];
            y += Ui.P(104) + Ui.P(10);
            RenderUpdate();   // 重建界面（换 DPI / 换屏）后把上次的更新结论放回来

            // 链接：三个按钮指向三个不同目标，互不重复
            y = Section(pg, pad, y, "项目链接");
            y = Row(pg, pad, y, pad + cw, Ui.P(ROWH),
                Btn("GitHub 主页", Pal.Accent, Color.White, () => OpenUrl(HOME, "GitHub 主页")),
                Btn("项目仓库", Pal.Btn, Pal.Text, () => OpenUrl(REPO, "项目仓库")),
                Btn("下载部署包", Pal.Btn, Pal.Text, () => OpenUrl(REL, "Releases 页"), true),
                Btn("复制版本信息", Pal.Btn, Pal.Text, () =>
                {
                    try
                    {
                        Clipboard.SetText("LX04 控制中心 " + BuildTag() + "  ·  " + REPO);
                        Log("✔ 版本信息已复制到剪贴板");
                    }
                    catch (Exception ex) { Log("✘ 复制失败：" + ex.Message); }
                }, true)) + Ui.P(SEC);

            // 运行环境：全部取本机真实值，不写死（放最后，给上面的交互让位）
            y = Section(pg, pad, y, "运行环境");
            var env = new InfoBox { Location = new Point(pad, y), Size = new Size(cw, Ui.P(20 + 9 * 17)) };
            env.Lines.AddRange(new[]
            {
                "版本      " + BuildTag(),
                "运行时    .NET " + Environment.Version.ToString(2) + " · win-x64 · 单文件 exe（需桌面运行时）",
                "程序      " + Application.ExecutablePath,
                "配置      " + Paths.ConfigFile,
                "项目      " + Paths.DiyRoot,
                "adb       " + Paths.Adb,
                "设备      " + Core.SERIAL,
                "日志      " + LogDir,
                "命令行    --layout / --netcheck / --hb / --shot / --diag / --update"
            });
            pg.Controls.Add(env);
            y += env.Height + Ui.P(4);

            // 说明与致谢压成一行：关于页要一屏放得下，细节留给 README
            y += Ui.P(2);
            var foot = Block(pg, pad, y, cw,
                "只读本机状态、不收集数据（仅「检查更新」访问 GitHub）；反馈走仓库 Issue，附「复制版本信息」定位更快。致谢 DroidDeck · adb · .NET WinForms，MIT 许可。",
                Color.FromArgb(140, 148, 168), 8.5f);
            pg.AutoScrollMinSize = new Size(0, foot.Bottom + Ui.P(GAP));
        }

        /// <summary>检查更新：结果写进关于页的「更新」框，有新版才出现「忽略此版本」。</summary>
        private void RunUpdateCheck()
        {
            if (busy) { Log("上一个操作还没结束"); return; }
            busy = true;
            ccUpd?.Set("检查中…", Pal.Muted, "正在查 GitHub");
            Log("== 检查更新 ==");
            Task.Run(() =>
            {
                Core.UpdateResult r;
                try { r = Core.FetchUpdate(); }
                catch (Exception ex) { r = new Core.UpdateResult { Current = Core.AppVersion, Error = ex.Message }; }
                try
                {
                    BeginInvoke(new Action(() =>
                    {
                        lastUpd = r;
                        foreach (var l in Core.CheckUpdateText(r)) Log(l);
                        RenderUpdate();
                        busy = false;
                    }));
                }
                catch { busy = false; }
            });
        }

        private void RenderUpdate()
        {
            var r = lastUpd;
            string state; Color color; string l1, l2;
            if (r == null)
            {
                state = "未检查"; color = Pal.Muted;
                l1 = "点「检查更新」比对下"; l2 = "当前 v" + Core.AppVersion;
            }
            else if (!r.Ok)
            {
                state = "检查失败"; color = Pal.Err;
                l1 = Short(r.Error, 22); l2 = "网络或代理问题";
            }
            else if (r.HasNew && r.Ignored)
            {
                state = "已忽略 " + r.Tag; color = Pal.Muted;
                l1 = "当前 v" + r.Current; l2 = "点「取消忽略」恢复";
            }
            else if (r.HasNew)
            {
                state = "有新版本 " + r.Tag; color = Pal.Warn;
                l1 = "当前 v" + r.Current; l2 = "下载部署包覆盖即可";
            }
            else
            {
                state = "已是最新"; color = Pal.Ok;
                l1 = "当前 v" + r.Current; l2 = "远端 " + r.Tag;
            }
            ccUpd?.Set(state, color, l1, l2);

            if (updIgnoreBtn != null)
            {
                bool show = r != null && r.Ok && r.HasNew;
                updIgnoreBtn.Visible = show;
                if (show)
                {
                    updIgnoreBtn.Text = r.Ignored ? "取消忽略 " + r.Tag : "忽略此版本 " + r.Tag;
                    // 文本变了宽度也得跟着变，否则「忽略此版本 v3.5」会被截成省略号
                    int tw = TextRenderer.MeasureText(updIgnoreBtn.Text, updIgnoreBtn.Font, Size.Empty, TextFormatFlags.NoPadding).Width;
                    updIgnoreBtn.Width = Math.Max(Ui.P(88), tw + Ui.P(34));
                }
            }
        }

        /// <summary>忽略 / 取消忽略：写进 config.json，重启也记得。</summary>
        private void ToggleIgnoreUpdate()
        {
            if (lastUpd == null || !lastUpd.Ok || !lastUpd.HasNew) { Log("先点「检查更新」"); return; }
            lastUpd.Ignored = !lastUpd.Ignored;
            Core.IgnoreVersion(lastUpd.Ignored ? lastUpd.Tag : "");
            Log(lastUpd.Ignored
                ? "· 已忽略 " + lastUpd.Tag + "，之后不再提示（随时点「取消忽略」恢复）"
                : "· 已恢复 " + lastUpd.Tag + " 的更新提示");
            RenderUpdate();
        }

        /// <summary>版式 / 链路 / 路径三件事一次跑完，结果并排写进三张卡。</summary>
        private void RunSelfCheck()
        {
            if (selfChecking) { Log("自检还在跑，等它回来"); return; }
            selfChecking = true;
            Log("== 自检：版式 / 链路 / 路径 ==");
            ccLayout?.Set("跑…", Pal.Muted, "正在量控件…");
            ccNet?.Set("跑…", Pal.Muted, "正在探链路…");
            ccPath?.Set("跑…", Pal.Muted, "正在解析路径…");

            Task.Run(() =>
            {
                string audit = "";
                List<string> net = null, pth = null;
                try { audit = (string)Invoke(new Func<string>(() => LayoutAudit())); } catch (Exception ex) { audit = "EX " + ex.Message; }
                try { net = Core.NetCheckReport(); } catch (Exception ex) { net = new List<string> { "EX " + ex.Message }; }
                try { pth = Core.PathsReport(); } catch (Exception ex) { pth = new List<string> { "EX " + ex.Message }; }

                // 版式：只数越界标记与页数，别把整份报告塞进卡片
                int bad = 0, pageCount = 0; string scale = "?";
                foreach (var line in audit.Split('\n'))
                {
                    if (line.IndexOf("[!]", StringComparison.Ordinal) >= 0) bad++;
                    if (line.TrimStart().StartsWith("--- page")) pageCount++;
                    if (line.StartsWith("scale=")) scale = line.Substring(6).Split(' ')[0];
                }
                string Val(List<string> l, string key, string dflt = "—")
                {
                    foreach (var x in l ?? new List<string>())
                        if (x.StartsWith(key)) return x.Substring(key.Length).Trim().TrimStart('=').Trim();
                    return dflt;
                }
                bool True(string v) => string.Equals(v, "True", StringComparison.OrdinalIgnoreCase);

                try
                {
                    BeginInvoke(new Action(() =>
                    {
                        ccLayout?.Set(bad == 0 ? "正常" : "越界 " + bad + " 处", bad == 0 ? Pal.Ok : Pal.Err,
                            pageCount + " 页 · 缩放 " + scale + "×",
                            bad == 0 ? "越界 0 处 · 无重叠" : "有控件压到边界，看 --layout");
                        Log(bad == 0
                            ? "✔ 版式：" + pageCount + " 页、" + scale + "× 缩放，无越界"
                            : "✘ 版式：越界 " + bad + " 处");

                        bool online = True(Val(net, "deviceOnline"));
                        bool rev = True(Val(net, "hasReverse18191"));
                        bool fwd = True(Val(net, "hasSshForward"));
                        ccNet?.Set(online ? (rev && fwd ? "就绪" : "缺隧道") : "未连接",
                            online ? (rev && fwd ? Pal.Ok : Pal.Warn) : Pal.Warn,
                            "设备 " + (online ? Short(Core.SERIAL, 20) : "不在线"),
                            "reverse " + (rev ? "✔" : "✘") + "  SSH " + (fwd ? "✔" : "✘") + "  连接 " + Val(net, "established"));
                        Log((online ? "✔ 链路：设备在线" : "✘ 链路：设备不在线") + "，reverse " + (rev ? "在" : "缺") + "，SSH " + (fwd ? "在" : "缺"));

                        bool ready = True(Val(pth, "ready"));
                        string diy = Val(pth, "diyRoot"), adb = Val(pth, "adb");
                        ccPath?.Set(ready ? "就绪" : "未就绪", ready ? Pal.Ok : Pal.Err,
                            Short(diy, 24),
                            "adb " + Short(System.IO.Path.GetFileName(adb ?? ""), 12) + "  配置 " + (System.IO.File.Exists(Paths.ConfigFile) ? "✔" : "✘"));
                        Log((ready ? "✔ 路径：项目根 " : "✘ 路径：未就绪 ") + diy);

                        selfChecking = false;
                    }));
                }
                catch { selfChecking = false; }
            });
        }

        /// <summary>路径显示用：太长就保留结尾，前面加省略号。</summary>
        private static string Short(string s, int max)
        {
            if (string.IsNullOrEmpty(s)) return "—";
            return s.Length <= max ? s : "…" + s.Substring(s.Length - (max - 1));
        }

        /// <summary>版本号只有一个来源：仓库根 VERSION → 编译时注入程序集 → 这里读；后面跟 exe 落盘时间。</summary>
        private static string BuildTag()
        {
            string ver = "v" + Core.AppVersion;
            try { return ver + "  ·  " + System.IO.File.GetLastWriteTime(Application.ExecutablePath).ToString("yyyy-MM-dd HH:mm") + " 构建"; }
            catch { return ver; }
        }

        /// <summary>侧栏那行短版本：v3.5.0 · 12-15 01:52</summary>
        private static string BuildTagShort()
        {
            string ver = "v" + Core.AppVersion;
            try { return ver + " · " + System.IO.File.GetLastWriteTime(Application.ExecutablePath).ToString("MM-dd HH:mm"); }
            catch { return ver; }
        }

        /// <summary>用默认浏览器打开链接；失败写日志而不是静默无反应。</summary>
        private void OpenUrl(string url, string what)
        {
            try
            {
                Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
                Log("已打开" + what + "：" + url);
            }
            catch (Exception ex) { Log("✘ 打开" + what + "失败：" + ex.Message + "（手动访问 " + url + "）"); }
        }

        // ---------------- 后台组件 ----------------
        private void BuildModules(Panel pg, int cw)
        {
            int pad = Ui.P(PAD), y = Ui.P(16);
            // 行数按实际组件数算：以后加/减组件，列表高度自己跟上，不会留空白也不会压到下面的按钮
            int rows = Math.Max(4, Core.Modules().Count);
            int listH = Ui.P(28 + rows * 28 + 12);
            list = new ModuleList { Location = new Point(pad, y), Size = new Size(cw, listH) };
            pg.Controls.Add(list);
            y += listH + Ui.P(SEC);

            // 这一页只留"管组件"的动作；打开目录、修链路这类跨页功能各自只在别处出现一次
            y = Row(pg, pad, y, pad + cw, Ui.P(ROWH),
                Btn("启动全部", Pal.Btn, Pal.Text, () => RunOp("启动全部", () => Core.StartAll())),
                Btn("停止全部", Color.FromArgb(127, 29, 29), Color.White, () => RunOp("停止全部", () => Core.StopAll())),
                Btn("重启选中", Pal.Btn, Pal.Text, RestartSelected),
                Btn("打开控台", Pal.Btn, Pal.Text, () => RunOp("打开控台", () => Core.OpenDeckOnDevice()), true)) + Ui.P(14);

            guard = new CheckBox
            {
                Text = "自动补隧道（reverse + SSH，每 10 秒巡检）",
                ForeColor = Pal.Muted,
                BackColor = Pal.Bg,
                FlatStyle = FlatStyle.Flat,
                AutoSize = true,
                Location = new Point(pad, y),
                Font = Ui.F("Microsoft YaHei UI", 8.5f)
            };
            pg.Controls.Add(guard);
            pg.AutoScrollMinSize = new Size(0, guard.Bottom + Ui.P(6));

            // 心跳摘要：进程在但卡死，这行会直接点名
            hbHint = new Label
            {
                Text = "",
                ForeColor = Pal.Muted,
                BackColor = Pal.Bg,
                AutoSize = true,
                Location = new Point(pad, guard.Bottom + Ui.P(6)),
                Font = Ui.F("Microsoft YaHei UI", 8.5f)
            };
            pg.Controls.Add(hbHint);

            // 开机自启：直接读写安装器铺下的那个 .lnk，界面与系统里永远同一份
            cbAuto = new CheckBox
            {
                Text = "开机自启（登录时静默拉起全部桥接）",
                ForeColor = Pal.Muted,
                BackColor = Pal.Bg,
                FlatStyle = FlatStyle.Flat,
                AutoSize = true,
                Location = new Point(pad, hbHint.Bottom + Ui.P(10)),
                Font = Ui.F("Microsoft YaHei UI", 8.5f)
            };
            cbAuto.CheckedChanged += (s, e) =>
            {
                if (syncing) return;
                Log(Core.SetAutostart(cbAuto.Checked));
                RefreshAuto();
            };
            pg.Controls.Add(cbAuto);

            autoHint = new Label
            {
                Text = "",
                ForeColor = Pal.Muted,
                BackColor = Pal.Bg,
                AutoSize = true,
                Location = new Point(pad, cbAuto.Bottom + Ui.P(6)),
                Font = Ui.F("Microsoft YaHei UI", 8.5f)
            };
            pg.Controls.Add(autoHint);
            RefreshAuto();
            pg.AutoScrollMinSize = new Size(0, autoHint.Bottom + Ui.P(GAP));
        }

        /// <summary>把自启项的真实状态贴回界面：勾选值 + 一行说明（指向旧目录时直接点名）。</summary>
        private void RefreshAuto()
        {
            if (cbAuto == null) return;
            string detail;
            string st = Core.AutostartState(out detail);
            syncing = true;
            cbAuto.Checked = st == "on";
            syncing = false;
            if (autoHint == null) return;
            if (st == "on") { autoHint.Text = "已开启：登录后自动拉起桥接，不弹窗口"; autoHint.ForeColor = Pal.Ok; }
            else if (st == "stale")
            {
                autoHint.Text = "指向旧目录 " + detail + "，勾一下即修复为当前项目";
                autoHint.ForeColor = Pal.Warn;
            }
            else { autoHint.Text = "未开启：需要开机后自动起桥接时再勾"; autoHint.ForeColor = Pal.Muted; }
        }

        // ---------------- 日志 ----------------
        private void BuildLog(Panel pg, int cw)
        {
            int pad = Ui.P(PAD);
            int top = Ui.P(16);
            int btnH = Ui.P(32);
            int btnY = pg.Height - Ui.P(GAP) - btnH;   // 按钮底边与内容区底边保持同一间距
            int cardH = Math.Max(Ui.P(120), btnY - Ui.P(GAP) - top);

            // 和别的页面一样落进圆角卡片里，而不是直接贴在页面底色上
            var shell = new CardPanel { Location = new Point(pad, top), Size = new Size(cw, cardH) };
            pg.Controls.Add(shell);

            int inner = Ui.P(12);
            logBox = new TextBox
            {
                Multiline = true,
                ReadOnly = true,
                ScrollBars = ScrollBars.Vertical,
                Location = new Point(inner, inner),
                Size = new Size(Math.Max(Ui.P(80), cardH > 0 ? shell.Width - inner * 2 : Ui.P(80)), Math.Max(Ui.P(60), shell.Height - inner * 2)),
                BackColor = Pal.Card2,
                ForeColor = Color.FromArgb(190, 198, 214),
                BorderStyle = BorderStyle.None,
                Font = Ui.F("Consolas", 8.5f)
            };
            if (buffer.Count > 0) logBox.Text = string.Join("\r\n", buffer) + "\r\n";
            shell.Controls.Add(logBox);
            try { Native.SetWindowTheme(logBox.Handle, "DarkMode_Explorer", null); } catch { }

            var clr = Btn("清空", Pal.Btn, Pal.Muted, () => { logBox.Clear(); buffer.Clear(); if (miniLog != null) miniLog.Text = ""; }, false, 80);
            clr.Height = btnH;
            var diag = Btn("导出诊断包", Pal.Btn, Pal.Text, ExportDiag, true, 104);
            var openLog = Btn("打开日志目录", Pal.Btn, Pal.Text, () =>
            {
                try
                {
                    Directory.CreateDirectory(LogDir);
                    Process.Start("explorer.exe", LogDir);
                    Log("日志目录：" + LogDir);
                }
                catch (Exception ex) { Log("✘ 打开日志目录失败：" + ex.Message); }
            }, true, 110);
            Row(pg, pad, btnY, pad + cw, btnH, clr, diag, openLog);
        }

        // ---------------- 语音控制 ----------------
        private void BuildVoice(Panel pg, int cw)
        {
            int pad = Ui.P(PAD), y = Ui.P(16);
            int gap = Ui.P(12);
            var cardW = SplitRow(cw, 3, gap);
            string[] caps = { "语音桥接", "播报门", "宠物任务桥" };
            Color[] cols = { Pal.Accent, Pal.Accent2, Pal.Violet };
            int cx = pad;
            for (int i = 0; i < 3; i++)
            {
                vcards[i] = new StatCard
                {
                    Caption = caps[i],
                    AccentColor = cols[i],
                    Location = new Point(cx, y),
                    Size = new Size(cardW[i], Ui.P(CARDH)),
                    Value = "—"
                };
                pg.Controls.Add(vcards[i]);
                cx += cardW[i] + gap;
            }
            y += Ui.P(CARDH) + Ui.P(SEC);

            y = Row(pg, pad, y, pad + cw, Ui.P(ROWH),
                Btn("启动语音", Pal.Accent, Color.White, () => RunOp("启动语音", () => Core.StartVoice())),
                Btn("停止语音", Color.FromArgb(127, 29, 29), Color.White, () => RunOp("停止语音", () => Core.StopVoice())),
                Btn("重启语音", Pal.Btn, Pal.Text, () => RunOp("重启语音", () =>
                {
                    var l = Core.StopVoice();
                    l.AddRange(Core.StartVoice());
                    return l;
                })),
                Btn("打开语音说明", Pal.Btn, Pal.Text, () =>
                {
                    var p = Paths.InDiy(@"voice\README.md");
                    if (!System.IO.File.Exists(p)) { Log("✘ 找不到语音说明：" + p); return; }
                    Process.Start("notepad.exe", p);
                }, true)) + Ui.P(GAP);

            notify = new CheckBox
            {
                Text = "任务完成播报（也可说：大肥鱼，打开任务播报）",
                ForeColor = Pal.Muted,
                BackColor = Pal.Bg,
                FlatStyle = FlatStyle.Flat,
                AutoSize = true,
                Location = new Point(pad, y),
                Font = Ui.F("Microsoft YaHei UI", 8.5f)
            };
            notify.CheckedChanged += (s, e) =>
            {
                if (syncing) return;
                if (Core.SetVoiceNotify(notify.Checked))
                    Log(notify.Checked ? "已开启任务完成播报" : "已关闭任务完成播报");
                else Log("✘ 写入 config.json 失败");
            };
            pg.Controls.Add(notify);
            y += notify.Height + Ui.P(14);

            var usage = Block(pg, pad, y, cw,
                "先喊「小爱同学」，等应答后说「大肥鱼，打开计算器」。\r\n" +
                "「大肥鱼」只是口令前缀，不带它的指令仍交给原厂小爱。",
                Color.FromArgb(168, 176, 196), 8.5f);
            y = usage.Bottom + Ui.P(GAP);

            cheat = new CheatPanel { Location = new Point(pad, y), Size = new Size(cw, Math.Max(Ui.P(140), pg.Height - y - Ui.P(GAP))) };
            cheat.Items = VoiceCheats();
            pg.Controls.Add(cheat);
            pg.AutoScrollMinSize = new Size(0, cheat.Bottom + Ui.P(GAP));
        }

        private static List<CheatPanel.Item> VoiceCheats()
        {
            var list = new List<CheatPanel.Item>();
            void G(string g, string[][] rows)
            {
                foreach (var r in rows) list.Add(new CheatPanel.Item { Group = g, Phrase = r[0], Desc = r[1] });
            }
            G("基础 / 电脑操作", new[]
            {
                new[] { "大肥鱼", "播报已连接" },
                new[] { "大肥鱼，测试", "播报「大肥鱼在，电脑控制已连接」" },
                new[] { "大肥鱼，打开计算器", "打开 Windows 计算器" },
                new[] { "大肥鱼，打开哔哩哔哩", "打开 B 站客户端" },
                new[] { "大肥鱼，关闭哔哩哔哩", "正常关闭 B 站客户端" },
                new[] { "大肥鱼，声音大一点 / 小一点", "调整电脑音量" },
            });
            G("媒体控制", new[]
            {
                new[] { "大肥鱼，暂停音乐 / 继续音乐", "控制系统媒体会话" },
                new[] { "大肥鱼，下一首 / 上一首", "切换当前播放器曲目" },
                new[] { "大肥鱼，电脑忙完了吗", "播报宠物桥任务状态" },
                new[] { "大肥鱼，查额度", "播报剩余额度" },
            });
            G("音箱屏幕切换", new[]
            {
                new[] { "大肥鱼，打开额度", "双额度全景页" },
                new[] { "大肥鱼，打开时钟 / 陪伴时钟", "陪伴时钟页" },
                new[] { "大肥鱼，切换女仆 / 猫咪 / 小蟹", "切换桌面角色" },
                new[] { "大肥鱼，切换GPT / Claude / Gemini / DeepSeek", "四大拟人立绘" },
                new[] { "大肥鱼，打开硬件监控 / 打开监控大字", "PC 硬件监控副屏" },
                new[] { "大肥鱼，打开音乐副屏 / 打开黑胶", "黑胶音乐副屏与反控台" },
                new[] { "大肥鱼，打开翻页时钟 / 打开番茄钟", "离线时钟 / 专注屏" },
                new[] { "大肥鱼，打开控台 / 打开宏键盘", "DIY 中枢 / 无线宏键盘" },
                new[] { "大肥鱼，打开天气 / 打开待办", "天气与待办立牌" },
                new[] { "大肥鱼，换壁纸 / 上一张壁纸", "切换本地壁纸" },
                new[] { "大肥鱼，暂停壁纸 / 继续壁纸", "控制壁纸播放" },
                new[] { "大肥鱼，打开壁纸 / 打开宠物", "切换显示应用" },
                new[] { "大肥鱼，关闭任务播报 / 打开任务播报", "保存任务播报开关" },
            });
            return list;
        }

        // ---------------- 日程编辑 ----------------
        private void BuildAgenda(Panel pg, int cw)
        {
            int pad = Ui.P(PAD), y = Ui.P(16);
            int colGap = Ui.P(20);
            int listW = (int)(cw * 0.56);
            // 两列合计必须正好等于内容宽度：右列宽度不设死下限，窄窗口下按剩余空间收缩，绝不越出右边线
            int rightW = Math.Max(Ui.P(200), cw - listW - colGap);
            int rightX = pad + cw - rightW;
            int listH = Math.Max(Ui.P(240), pg.Height - y - Ui.P(GAP));   // 左边列表上下留白与页面一致

            todoList = new TodoList { Location = new Point(pad, y), Size = new Size(listW, listH) };
            todoList.Toggle += it =>
            {
                int idx = todoList.Items.IndexOf(it);
                var err = Core.ToggleTodo(it.Id, idx, !it.Done);
                if (err != null) { Log("✘ " + err); return; }
                Log((it.Done ? "已取消完成：" : "已标记完成：") + it.Text);
                RequestRefresh();
            };
            todoList.Pick += it =>
            {
                editingId = it.Id;
                todoText.Text = it.Text;
                todoTag.Text = it.Tag;
                agendaHint.Text = "正在编辑「" + it.Text + "」：改完点「保存修改」，或点「添加」当新条目。";
            };
            pg.Controls.Add(todoList);

            int ry = y;
            var l1 = Block(pg, rightX, ry, rightW, "内容（≤40 字）", Pal.Muted, 8.5f);
            ry = l1.Bottom + Ui.P(6);
            todoText = new TextBox
            {
                Location = new Point(rightX, ry),
                Size = new Size(rightW, Ui.P(30)),
                Font = Ui.F("Microsoft YaHei UI", 9.5f),
                BackColor = Color.FromArgb(16, 19, 26),
                ForeColor = Pal.Text,
                BorderStyle = BorderStyle.FixedSingle
            };
            pg.Controls.Add(todoText);
            // 单行 TextBox 的高度由字体决定，写死 30 会算错后面的间距 —— 一律按控件真实高度往下排
            ry += todoText.Height + Ui.P(14);

            var l2 = Block(pg, rightX, ry, rightW, "分类（≤8 字，留空即「待办」）", Pal.Muted, 8.5f);
            ry = l2.Bottom + Ui.P(6);
            todoTag = new TextBox
            {
                Location = new Point(rightX, ry),
                Size = new Size(rightW, Ui.P(30)),
                Font = Ui.F("Microsoft YaHei UI", 9.5f),
                BackColor = Color.FromArgb(16, 19, 26),
                ForeColor = Pal.Text,
                BorderStyle = BorderStyle.FixedSingle
            };
            pg.Controls.Add(todoTag);
            ry += todoTag.Height + Ui.P(SEC);

            ry = Row(pg, rightX, ry, rightX + rightW, Ui.P(ROWH),
                Btn("添加", Pal.Accent, Color.White, AddAgenda),
                Btn("保存修改", Pal.Btn, Pal.Text, SaveAgenda),
                Btn("删除", Color.FromArgb(127, 29, 29), Color.White, DeleteAgenda)) + Ui.P(12);

            ry = Row(pg, rightX, ry, rightX + rightW, Ui.P(ROWH),
                Btn("完成 / 取消完成", Pal.Btn, Pal.Text, ToggleAgenda),
                Btn("清空已完成", Pal.Btn, Pal.Text, ClearDoneAgenda, true)) + Ui.P(14);

            agendaHint = Block(pg, rightX, ry, rightW,
                "点方框即打勾，音箱上勾选也会同步回来；点整行可选中后删除或完成。改完保存，立牌 1~2 秒刷新。",
                Color.FromArgb(140, 148, 168), 8.5f);
            pg.AutoScrollMinSize = new Size(0, Math.Max(todoList.Bottom, agendaHint.Bottom) + Ui.P(GAP));
        }

        private void AddAgenda()
        {
            if (todoText == null) return;
            var err = Core.AddTodo(todoText.Text, todoTag.Text);
            if (err != null) { Log("✘ " + err); return; }
            Log("已添加日程：" + todoText.Text.Trim());
            todoText.Clear();
            todoTag.Clear();
            editingId = null;
            agendaHint.Text = "已写入，立牌 1~2 秒内同步。";
            RequestRefresh();
        }

        private void SaveAgenda()
        {
            if (todoText == null) return;
            if (string.IsNullOrEmpty(editingId)) { Log("先在左边选一条要改的日程"); return; }
            int idx = todoList != null ? todoList.Items.FindIndex(x => x.Id == editingId) : -1;
            var err = Core.UpdateTodo(editingId, idx, todoText.Text, todoTag.Text);
            if (err != null) { Log("✘ " + err); return; }
            Log("已保存修改：" + todoText.Text.Trim());
            agendaHint.Text = "已保存，立牌 1~2 秒内同步。";
            RequestRefresh();
        }

        private void DeleteAgenda()
        {
            if (todoList == null || todoList.Selected < 0 || todoList.Selected >= todoList.Items.Count)
            { Log("先在左边选一条要删的日程"); return; }
            var it = todoList.Items[todoList.Selected];
            if (MessageBox.Show("删除「" + it.Text + "」？删了就没了，音箱立牌也会同步消失。", "删除日程",
                    MessageBoxButtons.YesNo, MessageBoxIcon.Warning) != DialogResult.Yes) return;
            var err = Core.DeleteTodo(it.Id, todoList.Selected);
            if (err != null) { Log("✘ " + err); return; }
            Log("已删除日程：" + it.Text);
            editingId = null;
            if (todoText != null) { todoText.Clear(); todoTag.Clear(); }
            RequestRefresh();
        }

        private void ToggleAgenda()
        {
            if (todoList == null || todoList.Selected < 0 || todoList.Selected >= todoList.Items.Count)
            { Log("先在左边选一条日程"); return; }
            var it = todoList.Items[todoList.Selected];
            var err = Core.ToggleTodo(it.Id, todoList.Selected, !it.Done);
            if (err != null) { Log("✘ " + err); return; }
            Log((it.Done ? "已取消完成：" : "已标记完成：") + it.Text);
            RequestRefresh();
        }

        private void ClearDoneAgenda()
        {
            int done = todoList != null ? todoList.Items.Count(x => x.Done) : 0;
            if (done == 0) { Log("没有已完成的日程，无需清空"); return; }
            if (MessageBox.Show("清空 " + done + " 条已完成的日程？", "清空已完成",
                    MessageBoxButtons.YesNo, MessageBoxIcon.Warning) != DialogResult.Yes) return;
            var err = Core.ClearDoneTodos();
            if (err != null) { Log("✘ " + err); return; }
            Log("已清空所有已完成日程");
            RequestRefresh();
        }

        private ContextMenuStrip DarkMenu()
        {            var m = new ContextMenuStrip
            {
                BackColor = Color.FromArgb(22, 26, 34),
                ForeColor = Pal.Text,
                Font = Ui.F("Microsoft YaHei UI", 9f),
                ShowImageMargin = false,
                Padding = new Padding(Ui.P(4))
            };
            m.Renderer = new DarkRenderer();
            return m;
        }

        // ---------------- 行为 ----------------
        private void Switch(int idx)
        {
            if (idx < 0 || idx >= pages.Count) return;
            bool same = (page == idx && pages[idx].Visible);
            page = idx;
            for (int i = 0; i < pages.Count; i++) pages[i].Visible = i == idx;
            for (int i = 0; i < navs.Count; i++) { navs[i].Active = i == idx; navs[i].Invalidate(); }
            // 切页时把新页面整块重画 + 整窗刷新，避免上一页残留
            pages[idx].BringToFront();
            if (!same) PlayPageTransition(pages[idx]);
            RepaintAll();
        }

        private System.Windows.Forms.Timer _pageAnim;
        private Control _pageAnimTarget;
        private float _pageAnimT;

        /// <summary>新页面从右侧滑入，180 ms 缓出；只移动整块面板，不动子控件，开销可以忽略。</summary>
        private void PlayPageTransition(Control pg)
        {
            try
            {
                var home = new Point(Ui.P(SIDE), Ui.P(TOP));
                pg.Location = new Point(home.X + Ui.P(26), home.Y + Ui.P(8));
                _pageAnimTarget = pg;
                _pageAnimT = 0f;

                if (_pageAnim == null)
                {
                    _pageAnim = new System.Windows.Forms.Timer { Interval = 15 };
                    _pageAnim.Tick += (s, e) =>
                    {
                        if (_pageAnimTarget == null || _pageAnimTarget.IsDisposed) { _pageAnim.Stop(); return; }
                        _pageAnimT += 0.08f;
                        float t = Math.Min(1f, _pageAnimT);
                        float k = 1f - (float)Math.Pow(1f - t, 3); // 缓出
                        var b = new Point(Ui.P(SIDE), Ui.P(TOP));
                        _pageAnimTarget.Location = new Point(
                            b.X + (int)Math.Round(Ui.P(26) * (1 - k)),
                            b.Y + (int)Math.Round(Ui.P(8) * (1 - k)));
                        if (t >= 1f) { _pageAnimTarget.Location = b; _pageAnim.Stop(); }
                    };
                }
                if (!_pageAnim.Enabled) _pageAnim.Start();
            }
            catch { }
        }

        public void SetPage(int idx) { pendingPage = idx; if (pages.Count > 0) Switch(idx); }

        /// <summary>给 --shot 用：截图前可以先跑动作（逗号分隔，如 selfcheck,update），文档图才看得到结果。</summary>
        public void ShotTrigger(string what)
        {
            foreach (var w in (what ?? "").Split(','))
            {
                string t = w.Trim();
                if (string.Equals(t, "selfcheck", StringComparison.OrdinalIgnoreCase)) RunSelfCheck();
                else if (string.Equals(t, "update", StringComparison.OrdinalIgnoreCase)) RunUpdateCheck();
            }
        }

        /// <summary>打开项目目录；目录不存在时给出可执行的下一步，而不是弹一个空资源管理器。</summary>
        private void OpenProjectFolder()
        {
            if (!Directory.Exists(Paths.ProjectDir))
            {
                Log("✘ 项目目录不存在：" + Paths.ProjectDir + "，用「更多 ▾ → 定位项目目录…」重新指定");
                return;
            }
            Process.Start("explorer.exe", Paths.ProjectDir);
        }

        /// <summary>布局自检：把每页每个控件的坐标、边距和越界情况列出来，改版式后跑一遍就知道有没有错位。</summary>
        public string LayoutAudit()
        {
            var sb = new System.Text.StringBuilder();
            int left = Ui.P(PAD);
            sb.AppendLine("scale=" + Ui.S.ToString("0.###") + "  client=" + ClientSize.Width + "x" + ClientSize.Height);
            for (int i = 0; i < pages.Count; i++)
            {
                var pg = (Panel)pages[i];
                int right = pg.Width - Ui.P(PAD) - ScrollReserve;   // 内容区右边线：与 ContentWidth 同一口径
                sb.AppendLine("--- page " + i + "  size=" + pg.Width + "x" + pg.Height
                              + "  contentRight=" + right
                              + "  scrollMin=" + pg.AutoScrollMinSize.Width + "x" + pg.AutoScrollMinSize.Height);
                int lastBottom = 0;
                foreach (Control c in pg.Controls)
                {
                    string flag = "";
                    if (c.Right > right + 1) flag += "  [!] 右溢出 " + (c.Right - right);
                    if (c.Left < left - 1) flag += "  [!] 左溢出 " + (left - c.Left);
                    string label = (c.Text ?? "").Replace("\r\n", " / ").Replace("\n", " / ");
                    if (label.Length > 24) label = label.Substring(0, 24) + "…";
                    sb.AppendLine("  " + c.GetType().Name.PadRight(12) + " x=" + c.Left.ToString().PadLeft(4)
                                  + " y=" + c.Top.ToString().PadLeft(4) + " w=" + c.Width.ToString().PadLeft(4)
                                  + " h=" + c.Height.ToString().PadLeft(4) + " right=" + c.Right.ToString().PadLeft(5)
                                  + "  " + label + flag);
                    lastBottom = Math.Max(lastBottom, c.Bottom);
                }
                sb.AppendLine("  bottom=" + lastBottom + "  底部留白=" + (pg.Height - lastBottom));
            }
            return sb.ToString();
        }
        

        private void RestartSelected()
        {
            if (list == null || list.Selected < 0 || list.Selected >= list.Items.Count) { Log("先在列表里选一行"); return; }
            var m = list.Items[list.Selected];
            RunOp("重启 " + m.Name, () => Core.RestartModule(m));
        }

        /// <summary>导出诊断包：运行日志页与关于页共用同一处入口，别写两份。</summary>
        private void ExportDiag() { RunOp("导出诊断包", () => Core.Diagnose()); }

        private void RunOp(string title, Func<List<string>> work)
        {
            if (busy) { Log("上一个操作还没结束"); return; }
            busy = true;
            Log("== " + title + " ==");
            Task.Run(() =>
            {
                List<string> lines;
                try { lines = work(); }
                catch (Exception ex) { lines = new List<string> { "异常: " + ex.Message }; }
                try
                {
                    BeginInvoke(new Action(() =>
                    {
                        foreach (var l in lines) Log(l);
                        busy = false;
                        RequestRefresh();
                    }));
                }
                catch { busy = false; }
            });
        }

        private void GuardTick(object s, EventArgs e)
        {
            if (guard == null || !guard.Checked || busy) return;
            Task.Run(() =>
            {
                if (!Core.DeviceOnline()) return;
                bool missingRev = !Core.HasReverse;
                bool missingFwd = !Core.HasSshForward;
                if (!missingRev && !missingFwd) return;
                try
                {
                    BeginInvoke(new Action(() =>
                    {
                        if (busy) return;
                        Log("检测到隧道丢失（" + (missingRev ? "reverse " : "") + (missingFwd ? "ssh-forward" : "") + "），自动补建…");
                        RunOp("自动补建隧道", () => Core.EnsureReverse());
                    }));
                }
                catch { }
            });
        }

        /// <summary>让用户手动指定项目根目录；写进 config.json 后重启生效。</summary>
        private void PickProjectRoot()
        {
            using (var dlg = new FolderBrowserDialog())
            {
                dlg.Description = "选到项目根目录（里面应有 Start-LX04All.ps1 / deploy）";
                dlg.ShowNewFolderButton = false;
                try { if (Directory.Exists(Paths.DiyRoot)) dlg.SelectedPath = Paths.DiyRoot; } catch { }
                if (dlg.ShowDialog(this) != DialogResult.OK) return;
                Paths.CfgSet("diyDir", dlg.SelectedPath);
                Log("已记住项目目录：" + dlg.SelectedPath + "，正在重启控制中心");
                try { Process.Start(Application.ExecutablePath); } catch { }
                Application.Exit();
            }
        }

        /// <summary>日志目录：%LOCALAPPDATA%\LX04Center\logs（按天分文件）。诊断包和「打开日志目录」都用它。</summary>
        public static string LogDir => Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "LX04Center", "logs");

        static readonly object LogFileLock = new object();

        /// <summary>写一份到磁盘：内存里那份关掉就没了，出问题时远程也没法查。</summary>
        static void AppendLogFile(string line)
        {
            try
            {
                lock (LogFileLock)
                {
                    Directory.CreateDirectory(LogDir);
                    string f = Path.Combine(LogDir, "hub-" + DateTime.Now.ToString("yyyyMMdd") + ".log");
                    var fi = new FileInfo(f);
                    if (fi.Exists && fi.Length > 4 * 1024 * 1024) File.Move(f, f + ".1", true);   // 单文件封顶 4 MB
                    File.AppendAllText(f, line + "\r\n", new System.Text.UTF8Encoding(false));
                }
            }
            catch { }   // 日志写不进去也不能影响主流程
        }

        private void Log(string msg)
        {
            string line = $"[{DateTime.Now:HH:mm:ss}] {msg}";
            AppendLogFile(line);
            buffer.Add(line);
            if (buffer.Count > 400) buffer.RemoveRange(0, buffer.Count - 400);
            if (logBox != null && !logBox.IsDisposed) logBox.AppendText(line + "\r\n");
            if (miniLog != null && !miniLog.IsDisposed)
            {
                var tail = buffer.Skip(Math.Max(0, buffer.Count - 6));
                miniLog.Text = string.Join("\r\n", tail);
            }
        }

        /// <summary>后台采集 + 前台套用：UI 线程不再等 adb / WMI，点击与切页始终跟手。</summary>
        private void RequestRefresh()
        {
            if (refreshing || IsDisposed || !IsHandleCreated) return;
            refreshing = true;
            Task.Run(() =>
            {
                Core.Snapshot snap = null;
                try { snap = Core.Capture(); } catch { }
                try
                {
                    BeginInvoke(new Action(() =>
                    {
                        refreshing = false;
                        if (snap != null && !IsDisposed) ApplyStatus(snap);
                    }));
                }
                catch { refreshing = false; }
            });
        }

        private void ApplyStatus(Core.Snapshot s)
        {
            bool dev = s.Dev, rev = s.Rev, ddRun = s.DdRun, ddListen = s.DdListen, ssh = s.Ssh;
            int conn = s.Conn, ddPid = s.DdPid;

            if (cards[0] != null)
            {
                cards[0].Update(dev ? "在线" : "离线", "USB · " + Core.SERIAL, dev ? Pal.Ok : Pal.Err);
                cards[1].Update(rev ? "已建立" : "缺失", $"连接 {conn} 条 · 18191", (rev && conn > 0) ? Pal.Ok : Pal.Err);
                cards[2].Update(ddRun ? "运行中" : "未运行",
                    ddRun ? $"PID {ddPid} · {(ddListen ? "监听中" : "未监听")}" : "DroidDeck 未启动",
                    (ddRun && ddListen) ? Pal.Ok : Pal.Warn);
                cards[3].Update(Core.SSH_PORT.ToString(), ssh ? "forward 已建立" : "未建立（点 SSH 会自动建）", ssh ? Pal.Ok : Pal.Muted);
            }

            // 进程在但心跳停了 = 卡死，比"没启动"更严重，优先级放在链路检查之后
            var hung = new List<ModuleItem>();
            int hbCount = 0, hbDead = 0;
            foreach (var m in s.Modules)
            {
                if (m.Kind == "服务") continue;
                if (m.Running) { hbCount++; if (m.State == "无响应") { hbDead++; hung.Add(m); } }
            }

            string verdict = !dev ? "● 设备离线" : !rev ? "● 隧道丢失" : conn == 0 ? "● 客户端未连" : !ddRun ? "● 服务未启动"
                : hung.Count > 0 ? "● " + hung.Count + " 个桥接无响应" : "● 一切正常";
            bool allOk = dev && rev && conn > 0 && ddRun && hung.Count == 0;
            if (pillText != null) { pillText.Text = verdict; pillText.ForeColor = allOk ? Pal.Ok : Pal.Err; }

            var lines = new List<string>
            {
                (allOk ? "✔ 链路正常" : "✘ 链路异常") + "   " + verdict,
                "device      : " + (dev ? "在线" : "离线") + "   (" + Core.SERIAL + ")",
                "reverse     : " + (s.RevText.Length == 0 ? "空（隧道丢失）" : s.RevText.Replace("\n", " ; ")),
                "bridge conn : " + conn + " 条  →  127.0.0.1:" + Core.DD_PORT,
                "droiddeck   : " + (ddRun ? "PID " + ddPid + " / " + (ddListen ? "监听中" : "未监听") : "未运行"),
                "ssh forward : " + (ssh ? "tcp:" + Core.SSH_PORT + " → 设备 2222 已建立" : "未建立（点一键重连自动补）"),
                "bridge hb   : " + (hbCount == 0 ? "无桥接在跑" : (hbCount - hbDead) + "/" + hbCount + " 心跳正常" + (hbDead > 0 ? "，" + string.Join("、", hung.ConvertAll(m => m.Name)) + " 已卡死" : "")),
                "net         : 设备与电脑不同网段，无 LAN 回落，只能靠 adb reverse"
            };
            if (info != null) info.SetLines(lines);
            if (info2 != null) info2.SetLines(lines);

            if (list != null)
            {
                int sel = list.Selected;
                list.Items = s.Modules;
                list.PetQ = Core.ReadPetQuota();
                list.Selected = (sel >= 0 && sel < list.Items.Count) ? sel : -1;
                list.Invalidate();
            }

            if (hbHint != null)
            {
                if (hbCount == 0) { hbHint.Text = "心跳：当前没有桥接在跑"; hbHint.ForeColor = Pal.Muted; }
                else if (hbDead > 0)
                {
                    var names = string.Join("、", hung.ConvertAll(m => m.Name)) + "（" + ((int)hung[0].HbAge) + " 秒无心跳）";
                    hbHint.Text = "心跳：进程在但已卡死 —— " + names + "，点「重启选中」";
                    hbHint.ForeColor = Pal.Err;
                }
                else { hbHint.Text = "心跳：" + hbCount + "/" + hbCount + " 桥接正常（15 秒内有心跳）"; hbHint.ForeColor = Pal.Ok; }
            }

            var vs = s.Voice ?? new Core.VoiceState();
            if (vcards[0] != null)
            {
                vcards[0].Update(vs.Connected ? "已连接" : "未连接",
                    vs.Connected ? $"PID {vs.Pid} · 触发词 {vs.Trigger}" : "点「启动语音」拉起",
                    vs.Connected ? Pal.Ok : Pal.Err);
                vcards[1].Update(vs.Gate ? "就绪" : "未就绪",
                    vs.Gate ? "io.lx04.voicegate 已接管播报" : "口令出现时可能被原厂播报盖住",
                    vs.Gate ? Pal.Ok : Pal.Warn);
                vcards[2].Update(vs.Pet > 0 ? "运行中" : "未运行",
                    vs.Pet > 0 ? $"PID {vs.Pet} · 任务状态源" : "宠物桥未启动",
                    vs.Pet > 0 ? Pal.Ok : Pal.Muted);
            }
            if (notify != null && notify.Checked != vs.Notify)
            {
                syncing = true;
                notify.Checked = vs.Notify;
                syncing = false;
            }

            if (todoList != null && s.Todos != null)
            {
                var sig = string.Join("|", s.Todos.Select(t => t.Id + (t.Done ? "1" : "0") + t.Text + t.Tag));
                if (sig != todoSig)
                {
                    todoSig = sig;
                    string selId = (todoList.Selected >= 0 && todoList.Selected < todoList.Items.Count)
                        ? todoList.Items[todoList.Selected].Id : null;
                    todoList.Items = s.Todos;
                    todoList.Selected = selId == null ? -1 : s.Todos.FindIndex(t => t.Id == selId);
                    todoList.Invalidate();
                }
            }
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            base.OnPaint(e);
            using (var pen = new Pen(Color.FromArgb(46, 52, 68))) e.Graphics.DrawRectangle(pen, 0, 0, Width - 1, Height - 1);
        }
    }

    internal class DarkRenderer : ToolStripProfessionalRenderer
    {
        public DarkRenderer() : base(new DarkColors()) { }
        protected override void OnRenderItemText(ToolStripItemTextRenderEventArgs e)
        {
            e.TextColor = e.Item.Selected ? Color.White : Pal.Text;
            base.OnRenderItemText(e);
        }
    }

    internal class DarkColors : ProfessionalColorTable
    {
        public override Color ToolStripDropDownBackground => Color.FromArgb(22, 26, 34);
        public override Color MenuItemSelected => Color.FromArgb(48, 56, 74);
        public override Color MenuItemBorder => Color.FromArgb(70, 80, 100);
        public override Color MenuBorder => Color.FromArgb(48, 54, 68);
        public override Color ImageMarginGradientBegin => Color.FromArgb(22, 26, 34);
        public override Color ImageMarginGradientMiddle => Color.FromArgb(22, 26, 34);
        public override Color ImageMarginGradientEnd => Color.FromArgb(22, 26, 34);
        public override Color SeparatorDark => Color.FromArgb(48, 54, 68);
        public override Color SeparatorLight => Color.FromArgb(48, 54, 68);
    }

    internal static class Native
    {
        public const uint SWP_NOMOVE = 0x0002;
        public const uint SWP_NOZORDER = 0x0004;
        public const uint SWP_NOACTIVATE = 0x0010;

        [DllImport("user32.dll")] public static extern bool ReleaseCapture();
        [DllImport("user32.dll")] public static extern IntPtr SendMessage(IntPtr hWnd, int msg, int wParam, int lParam);
        [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr hWnd, IntPtr after, int x, int y, int cx, int cy, uint flags);
        [DllImport("uxtheme.dll", CharSet = CharSet.Unicode)] public static extern int SetWindowTheme(IntPtr hWnd, string subApp, string subIdList);
        [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
        [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr hWnd, int cmd);
        [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hWnd);
        [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr hWnd, IntPtr hdc, uint flags);
        [DllImport("user32.dll")] public static extern bool RedrawWindow(IntPtr hWnd, IntPtr updateRect, IntPtr updateRgn, uint flags);

        public const uint RDW_INVALIDATE = 0x0001;
        public const uint RDW_ERASE = 0x0004;
        public const uint RDW_ALLCHILDREN = 0x0080;
        public const uint RDW_UPDATENOW = 0x0100;
    }

    internal static class Program
    {
        /// <summary>日志目录（MainForm 负责写，命令行 --diag 与关于页也要读，这里转一层）。</summary>
        public static string LogDir => MainForm.LogDir;

        [STAThread]
        static void Main(string[] args)
        {
            try { MainCore(args); }
            catch (Exception ex)
            {
                try { System.IO.File.WriteAllText(System.IO.Path.Combine(System.IO.Path.GetTempPath(), "LX04Center-fatal.log"), ex.ToString()); } catch { }
                throw;
            }
        }

        static void MainCore(string[] args)
        {
            Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);

            if (args.Length >= 2 && args[0] == "--layout")
            {
                if (args.Length >= 3) MainForm.ForceScale = float.Parse(args[2], System.Globalization.CultureInfo.InvariantCulture);
                var f = new MainForm();
                var t = new System.Windows.Forms.Timer { Interval = 1500 };
                t.Tick += (s, e) =>
                {
                    t.Stop();
                    try { System.IO.File.WriteAllText(args[1], f.LayoutAudit(), new System.Text.UTF8Encoding(false)); }
                    catch { }
                    f.Close();
                };
                f.Shown += (s, e) => t.Start();
                Application.Run(f);
                return;
            }

            if (args.Length >= 2 && args[0] == "--shot")
            {
                if (args.Length >= 5) MainForm.ForceScale = float.Parse(args[4], System.Globalization.CultureInfo.InvariantCulture);
                var f = new MainForm();
                int pg = args.Length >= 3 ? int.Parse(args[2]) : 0;
                int dly = args.Length >= 4 ? int.Parse(args[3]) : 1800;   // 第 4 个参数可指定延迟，便于抓动画中间帧
                var t = new System.Windows.Forms.Timer { Interval = Math.Max(16, dly) };
                t.Tick += (s, e) =>
                {
                    t.Stop();
                    try
                    {
                        var bmp = new Bitmap(f.Width, f.Height);
                        f.DrawToBitmap(bmp, new Rectangle(0, 0, f.Width, f.Height));
                        bmp.Save(args[1], System.Drawing.Imaging.ImageFormat.Png);
                        bmp.Dispose();
                    }
                    catch { }
                    f.Close();
                };
                f.Shown += (s, e) =>
                {
                    f.SetPage(pg);
                    if (args.Length >= 6) f.ShotTrigger(args[5]);
                    t.Start();
                };
                Application.Run(f);
                return;
            }

            if (args.Length >= 2 && args[0] == "--pwin")
            {
                var f = new MainForm();
                int pg3 = args.Length >= 3 ? int.Parse(args[2]) : 0;
                var t3 = new System.Windows.Forms.Timer { Interval = 2200 };
                t3.Tick += (s, e) =>
                {
                    t3.Stop();
                    try
                    {
                        using (var bmp = new Bitmap(Math.Max(1, f.Width), Math.Max(1, f.Height)))
                        {
                            using (var g = Graphics.FromImage(bmp))
                            {
                                IntPtr hdc = g.GetHdc();
                                Native.PrintWindow(f.Handle, hdc, 2); // PW_RENDERFULLCONTENT：取合成后真实像素
                                g.ReleaseHdc(hdc);
                            }
                            bmp.Save(args[1], System.Drawing.Imaging.ImageFormat.Png);
                        }
                    }
                    catch (Exception ex) { try { System.IO.File.WriteAllText(args[1] + ".err", ex.ToString()); } catch { } }
                    f.Close();
                };
                f.Shown += (s, e) => { f.SetPage(pg3); t3.Start(); };
                Application.Run(f);
                return;
            }

            if (args.Length >= 2 && args[0] == "--livecap")
            {
                var f = new MainForm { TopMost = true };
                int pg2 = args.Length >= 3 ? int.Parse(args[2]) : 0;
                var t2 = new System.Windows.Forms.Timer { Interval = 2600 };
                t2.Tick += (s, e) =>
                {
                    t2.Stop();
                    try
                    {
                        var r = f.Bounds;
                        using (var bmp = new Bitmap(r.Width, r.Height))
                        {
                            using (var g = Graphics.FromImage(bmp))
                                g.CopyFromScreen(r.Location, Point.Empty, r.Size);
                            bmp.Save(args[1], System.Drawing.Imaging.ImageFormat.Png);
                        }
                    }
                    catch (Exception ex) { try { System.IO.File.WriteAllText(args[1] + ".err", ex.ToString()); } catch { } }
                    f.Close();
                };
                f.Shown += (s, e) => { f.SetPage(pg2); f.Activate(); t2.Start(); };
                Application.Run(f);
                return;
            }

            if (args.Length >= 1 && args[0] == "--shutdown")
            {
                var lines = Core.Shutdown();
                try { System.IO.File.WriteAllLines(System.IO.Path.Combine(AppContext.BaseDirectory, "shutdown.log"), lines); } catch { }
                return;
            }

            if (args.Length >= 2 && args[0] == "--paths")
            {
                // 排障用：把解析出来的路径写进文件，确认程序到底在找哪儿
                System.IO.File.WriteAllLines(args[1], Core.PathsReport(), new System.Text.UTF8Encoding(false));
                return;
            }

            if (args.Length >= 2 && args[0] == "--update-selftest")
            {
                // 忽略此版本的离线自检：不联网，只验配置读写与文案分支
                var lines = new List<string>();
                try { lines.AddRange(Core.UpdateSelftest()); }
                catch (Exception ex) { lines.Add("EX " + ex.Message); }
                System.IO.File.WriteAllLines(args[1], lines, new System.Text.UTF8Encoding(false));
                return;
            }

            if (args.Length >= 2 && args[0] == "--update")
            {
                // 检查更新自检：把比对结果写到指定文件
                var lines = new List<string>();
                try { lines.AddRange(Core.CheckUpdate()); }
                catch (Exception ex) { lines.Add("EX " + ex.Message); }
                System.IO.File.WriteAllLines(args[1], lines, new System.Text.UTF8Encoding(false));
                return;
            }

            if (args.Length >= 2 && args[0] == "--autostart")
            {
                // 脚本化开关自启（界面上的复选框走的是同一个 Core.SetAutostart）
                string mode = args[1].Trim().ToLowerInvariant();
                string msg = mode == "status" ? Core.AutostartState(out var d) + " " + d : Core.SetAutostart(mode == "on" || mode == "1" || mode == "true");
                if (args.Length >= 3) System.IO.File.WriteAllText(args[2], msg, new System.Text.UTF8Encoding(false));
                return;
            }

            if (args.Length >= 2 && args[0] == "--hb")
            {
                // 心跳自检：一次性打印各桥接的心跳年龄与判定，便于无人值守验证
                var lines = new List<string>();
                lines.Add("version=" + Core.AppVersion);
                lines.Add("hb_dir=" + Core.HB_DIR + (System.IO.Directory.Exists(Core.HB_DIR) ? "" : " (不存在)"));
                lines.Add("fresh_sec=" + Core.HB_FRESH_SEC);
                try
                {
                    foreach (var m in Core.Modules())
                    {
                        lines.Add(string.Format("{0,-8} run={1,-5} hbAge={2,-7} state={3}  {4}",
                            m.Key, m.Running, m.HbAge < 0 ? "none" : ((int)m.HbAge) + "s", m.State, Core.HbText(m)));
                    }
                }
                catch (Exception ex) { lines.Add("EX " + ex.Message); }
                System.IO.File.WriteAllLines(args[1], lines, new System.Text.UTF8Encoding(false));
                return;
            }

            if (args.Length >= 2 && args[0] == "--diag")
            {
                // 命令行导出诊断包：把结果同时写到指定文件，便于远程排查
                var lines = new List<string>();
                try
                {
                    lines.Add("version=" + Core.AppVersion);
                    lines.AddRange(Core.Diagnose());
                }
                catch (Exception ex) { lines.Add("EX " + ex.Message); }
                System.IO.File.WriteAllLines(args[1], lines, new System.Text.UTF8Encoding(false));
                return;
            }

            if (args.Length >= 2 && args[0] == "--netcheck")
            {
                // 链路探测自检：确认 socket 直读与命令行口径一致
                System.IO.File.WriteAllLines(args[1], Core.NetCheckReport(), new System.Text.UTF8Encoding(false));
                return;
            }

            if (args.Length >= 2 && args[0] == "--bench")
            {
                // 性能基准：把最吃时间的几条路径各跑几遍，输出毫秒数
                var sb = new System.Text.StringBuilder();
                void Bench(string name, int loops, Func<object> fn)
                {
                    fn(); // 预热
                    var sw = System.Diagnostics.Stopwatch.StartNew();
                    for (int i = 0; i < loops; i++) fn();
                    sw.Stop();
                    sb.AppendLine($"{name,-28} 总 {sw.ElapsedMilliseconds,6} ms   单次 {sw.ElapsedMilliseconds / (double)loops,7:0.00} ms");
                }

                Bench("Modules() 冷扫描", 5, () => { Core.InvalidateModules(); return Core.Modules(); });
                Bench("Modules() 命中缓存", 5, () => Core.Modules());
                Bench("EstablishedTo()", 5, () => Core.EstablishedTo(Core.DD_PORT));
                Bench("PortListening()", 5, () => Core.PortListening(Core.DD_PORT));
                Bench("DeviceOnline()", 3, () => Core.DeviceOnline());
                Bench("ReverseList()", 3, () => Core.ReverseList());
                Bench("VoiceStatus()", 10, () => Core.VoiceStatus());
                Bench("LoadTodos()", 10, () => Core.LoadTodos());
                Bench("Capture() 整轮刷新", 3, () => { Core.InvalidateModules(); return Core.Capture(); });
                System.IO.File.WriteAllText(args[1], sb.ToString(), new System.Text.UTF8Encoding(false));
                return;
            }

            if (args.Length >= 2 && args[0] == "--todo-selftest")
            {
                // 日程读写自检：在临时文件上跑增改勾删，结果写入 args[1]
                var tmp = System.IO.Path.Combine(System.IO.Path.GetTempPath(), "lx04-todos-selftest.json");
                System.IO.File.WriteAllText(tmp, "[]", new System.Text.UTF8Encoding(false));
                var realPath = Core.TODOS_PATH;
                Core.TODOS_PATH = tmp;
                var o = new List<string>();
                try
                {
                    o.Add("add1 = " + (Core.AddTodo("测试一", "工作") ?? "ok"));
                    System.Threading.Thread.Sleep(5);
                    o.Add("add2 = " + (Core.AddTodo("测试二", "") ?? "ok"));
                    o.Add("add3 = " + (Core.AddTodo("超过四十字的超长内容测试超过四十字的超长内容测试超过四十字的超长内容测试", "x") ?? "ok"));
                    var items = Core.LoadTodos();
                    o.Add("count = " + items.Count + " | ids 唯一 = " + (items.Select(x => x.Id).Distinct().Count() == items.Count));
                    if (items.Count > 0)
                    {
                        o.Add("update = " + (Core.UpdateTodo(items[0].Id, 0, "测试一改", "组会") ?? "ok"));
                        o.Add("toggle = " + (Core.ToggleTodo(items[0].Id, 0, true) ?? "ok"));
                        o.Add("after = " + Core.LoadTodos()[0].Text + "/" + Core.LoadTodos()[0].Tag + "/" + Core.LoadTodos()[0].Done);
                        o.Add("delete = " + (Core.DeleteTodo(items[0].Id, 0) ?? "ok"));
                        o.Add("left = " + Core.LoadTodos().Count);
                    }
                    o.Add("clearDone = " + (Core.ClearDoneTodos() ?? "ok"));
                    o.Add("json = " + System.IO.File.ReadAllText(tmp).Replace("\r", "").Replace("\n", " "));
                }
                catch (Exception ex) { o.Add("EX " + ex.Message); }
                finally { Core.TODOS_PATH = realPath; }
                System.IO.File.WriteAllLines(args[1], o, new System.Text.UTF8Encoding(false));
                return;
            }

            // 单实例：再双击只把已有窗口提到前台，避免两个窗口叠在一起、也避免两套轮询把机器拖慢
            bool isNew;
            var mutex = new System.Threading.Mutex(true, @"Global\LX04Center.SingleInstance", out isNew);
            if (!isNew)
            {
                foreach (var p in Process.GetProcessesByName("LX04Center"))
                {
                    var h = p.MainWindowHandle;
                    if (h == IntPtr.Zero) continue;
                    if (Native.IsIconic(h)) Native.ShowWindow(h, 9);
                    Native.SetForegroundWindow(h);
                    break;
                }
                return;
            }

            try { Application.Run(new MainForm()); }
            finally { GC.KeepAlive(mutex); }
        }
    }
}
