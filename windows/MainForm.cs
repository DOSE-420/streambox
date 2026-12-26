using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace StreamBoxAudio;

sealed class MainForm : Form
{
    const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    const string RunValueName = "StreamBoxAudio";

    static readonly int[] Bitrates = { 256, 192, 128, 0 };   // kbps, 0 = lossless

    [DllImport("dwmapi.dll")]
    static extern int DwmSetWindowAttribute(IntPtr hwnd, int attribute, ref int value, int size);

    readonly StreamServer _server;
    readonly Icon _icon = Theme.MakeIcon();
    readonly NotifyIcon _tray;
    readonly GlyphIcon _statusIcon;
    readonly Label _title;
    readonly Label _sub;
    readonly Button _disconnect;
    readonly TextBox _nameBox;
    readonly ComboBox _quality;
    readonly ComboBox _rate;
    readonly Label _rateHint;
    readonly CheckBox _startup;

    bool _allowShow;
    bool _exiting;

    public MainForm(StreamServer server, bool startHidden)
    {
        _server = server;
        _allowShow = !startHidden;

        Text = "StreamBox Audio";
        Icon = _icon;
        BackColor = Theme.Bg;
        ForeColor = Theme.Text;
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        AutoScaleDimensions = new SizeF(96F, 96F);
        AutoScaleMode = AutoScaleMode.Dpi;
        ClientSize = new Size(440, 590);

        // ---- brand ----
        var logo = new RoundedPanel { Location = new Point(24, 16), Size = new Size(34, 34), Radius = 10, Fill = Theme.Accent, BackColor = Theme.Bg };
        logo.Controls.Add(new GlyphIcon(GlyphKind.Wave, Theme.OnAccent, Theme.Accent, 22) { Location = new Point(6, 6) });
        Controls.Add(logo);
        var brand1 = Caption("STREAMBOX", Theme.Display(20), Theme.Text, 68, 16, Theme.Bg);
        var brand2 = Caption("AUDIO", Theme.Display(20), Theme.Accent, 68 + brand1.PreferredWidth - 6, 16, Theme.Bg);
        Controls.Add(brand1);
        Controls.Add(brand2);

        // ---- status card ----
        var statusCard = new RoundedPanel { Location = new Point(20, 66), Size = new Size(400, 132), Radius = 20 };
        var tile = new RoundedPanel { Location = new Point(22, 22), Size = new Size(58, 58), Radius = 16, Fill = Theme.Input, BackColor = Theme.Card };
        _statusIcon = new GlyphIcon(GlyphKind.Wifi, Theme.Muted, Theme.Input, 30) { Location = new Point(14, 14) };
        tile.Controls.Add(_statusIcon);
        _title = Caption("WAITING", Theme.Display(28), Theme.Text, 94, 16, Theme.Card);
        _sub = Caption("", Theme.Body(10), Theme.Muted, 96, 62, Theme.Card);
        _sub.AutoSize = false;
        _sub.Size = new Size(290, 22);
        _sub.AutoEllipsis = true;

        _disconnect = new Button
        {
            Text = "Disconnect",
            Location = new Point(96, 92),
            Size = new Size(120, 28),
            FlatStyle = FlatStyle.Flat,
            ForeColor = Theme.Danger,
            BackColor = Theme.Card,
            Font = Theme.Body(9, bold: true),
            Cursor = Cursors.Hand,
            Visible = false
        };
        _disconnect.FlatAppearance.BorderColor = Theme.Danger;
        _disconnect.FlatAppearance.BorderSize = 1;
        _disconnect.Click += (_, _) => _server.DisconnectClient();

        statusCard.Controls.Add(tile);
        statusCard.Controls.Add(_title);
        statusCard.Controls.Add(_sub);
        statusCard.Controls.Add(_disconnect);
        Controls.Add(statusCard);

        // ---- settings card ----
        var card = new RoundedPanel { Location = new Point(20, 214), Size = new Size(400, 312), Radius = 20 };

        // name
        card.Controls.Add(new GlyphIcon(GlyphKind.User, Theme.Accent, Theme.Card) { Location = new Point(24, 22) });
        card.Controls.Add(Caption("NAME SHOWN ON YOUR PHONE", Theme.Body(8, bold: true), Theme.Muted, 58, 16, Theme.Card));
        var nameWrap = new RoundedPanel { Location = new Point(58, 38), Size = new Size(318, 36), Radius = 10, Fill = Theme.Input, BackColor = Theme.Card };
        _nameBox = new TextBox
        {
            Location = new Point(12, 8),
            Width = 294,
            BorderStyle = BorderStyle.None,
            BackColor = Theme.Input,
            ForeColor = Theme.Text,
            Font = Theme.Body(10),
            PlaceholderText = Environment.MachineName,
            Text = AppSettings.Current.DisplayName
        };
        _nameBox.Leave += (_, _) =>
        {
            AppSettings.Current.DisplayName = _nameBox.Text.Trim();
            AppSettings.Current.Save();
        };
        nameWrap.Controls.Add(_nameBox);
        card.Controls.Add(nameWrap);

        // quality
        card.Controls.Add(new GlyphIcon(GlyphKind.Wave, Theme.Accent, Theme.Card) { Location = new Point(24, 94) });
        card.Controls.Add(Caption("SOUND QUALITY", Theme.Body(8, bold: true), Theme.Muted, 58, 88, Theme.Card));
        _quality = MakeCombo(58, 110, 318, new[]
        {
            "Maximum  ·  Opus 256 kbps (recommended)",
            "High  ·  Opus 192 kbps",
            "Standard  ·  Opus 128 kbps",
            "Lossless  ·  CD-grade PCM (needs strong Wi-Fi)"
        });
        int qi = Array.IndexOf(Bitrates, AppSettings.Current.BitrateKbps);
        _quality.SelectedIndex = qi >= 0 ? qi : 0;
        _quality.SelectedIndexChanged += (_, _) =>
        {
            AppSettings.Current.BitrateKbps = Bitrates[_quality.SelectedIndex];
            AppSettings.Current.Save();
            UpdateRateHint();
        };
        card.Controls.Add(_quality);

        // sample rate
        card.Controls.Add(new GlyphIcon(GlyphKind.Tune, Theme.Accent, Theme.Card) { Location = new Point(24, 160) });
        card.Controls.Add(Caption("SAMPLE RATE (HZ)", Theme.Body(8, bold: true), Theme.Muted, 58, 154, Theme.Card));
        _rate = MakeCombo(58, 176, 318, new[]
        {
            "48,000 Hz  ·  Studio (recommended)",
            "44,100 Hz  ·  CD",
            "96,000 Hz  ·  Hi-res",
            "24,000 Hz  ·  Low bandwidth",
            "16,000 Hz  ·  Voice"
        });
        int ri = Array.IndexOf(Protocol.SampleRates, AppSettings.Current.SampleRate);
        _rate.SelectedIndex = ri >= 0 ? ri : 0;
        _rate.SelectedIndexChanged += (_, _) =>
        {
            AppSettings.Current.SampleRate = Protocol.SampleRates[_rate.SelectedIndex];
            AppSettings.Current.Save();
            UpdateRateHint();
        };
        card.Controls.Add(_rate);

        _rateHint = Caption("", Theme.Body(9), Theme.Muted, 58, 212, Theme.Card);
        _rateHint.AutoSize = false;
        _rateHint.Size = new Size(318, 44);
        card.Controls.Add(_rateHint);

        // startup
        _startup = new CheckBox
        {
            Text = "Start with Windows (runs in the tray)",
            Location = new Point(58, 268),
            AutoSize = true,
            ForeColor = Theme.Text,
            BackColor = Theme.Card,
            FlatStyle = FlatStyle.Flat,
            Font = Theme.Body(9.5f),
            Cursor = Cursors.Hand
        };
        _startup.FlatAppearance.BorderColor = Theme.Muted;
        _startup.FlatAppearance.CheckedBackColor = Theme.Accent;
        _startup.Checked = IsStartupEnabled();
        _startup.CheckedChanged += (_, _) => SetStartupEnabled(_startup.Checked);
        card.Controls.Add(_startup);
        Controls.Add(card);

        UpdateRateHint();

        // ---- footer ----
        Controls.Add(new GlyphIcon(GlyphKind.Monitor, Theme.Muted, Theme.Bg, 18) { Location = new Point(24, 540) });
        var ips = Protocol.LocalAddresses();
        var footer = Caption(
            "This PC: " + (ips.Count > 0 ? string.Join(", ", ips) : "no network found") +
            "\nPhones find it automatically. Otherwise type this IP into the phone app.",
            Theme.Body(9), Theme.Muted, 50, 538, Theme.Bg);
        footer.AutoSize = false;
        footer.Size = new Size(370, 40);
        Controls.Add(footer);

        // ---- tray icon ----
        var menu = new ContextMenuStrip();
        menu.Items.Add("Open", null, (_, _) => ShowWindow());
        menu.Items.Add("Disconnect phone", null, (_, _) => _server.DisconnectClient());
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Exit", null, (_, _) => ExitApp());

        _tray = new NotifyIcon
        {
            Icon = _icon,
            Visible = true,
            ContextMenuStrip = menu,
            Text = "StreamBox Audio"
        };
        _tray.DoubleClick += (_, _) => ShowWindow();

        _ = Handle; // create the window handle now so BeginInvoke works even when starting hidden

        _server.ActiveClientChanged += OnActiveClientChanged;
        UpdateStatus(_server.ActiveClient);
    }

    static Label Caption(string text, Font font, Color color, int x, int y, Color back) => new()
    {
        Text = text,
        Font = font,
        ForeColor = color,
        BackColor = back,
        Location = new Point(x, y),
        AutoSize = true
    };

    static ComboBox MakeCombo(int x, int y, int width, string[] items)
    {
        var combo = new ComboBox
        {
            Location = new Point(x, y),
            Width = width,
            DropDownStyle = ComboBoxStyle.DropDownList,
            FlatStyle = FlatStyle.Flat,
            BackColor = Theme.Input,
            ForeColor = Theme.Text,
            Font = Theme.Body(10),
            DrawMode = DrawMode.OwnerDrawFixed,
            ItemHeight = 26
        };
        combo.Items.AddRange(items);
        combo.DrawItem += (_, e) =>
        {
            if (e.Index < 0) return;
            bool selected = (e.State & DrawItemState.Selected) != 0;
            using (var b = new SolidBrush(selected ? Color.White : Theme.Input))
                e.Graphics.FillRectangle(b, e.Bounds);
            var bounds = new Rectangle(e.Bounds.X + 8, e.Bounds.Y, e.Bounds.Width - 8, e.Bounds.Height);
            TextRenderer.DrawText(e.Graphics, combo.Items[e.Index]?.ToString() ?? "", Theme.Body(10), bounds,
                selected ? Theme.OnAccent : Theme.Text,
                TextFormatFlags.VerticalCenter | TextFormatFlags.Left | TextFormatFlags.EndEllipsis);
        };
        return combo;
    }

    void UpdateRateHint()
    {
        int rate = Protocol.SampleRates[Math.Max(0, _rate.SelectedIndex)];
        int kbps = Bitrates[Math.Max(0, _quality.SelectedIndex)];

        string text;
        if (rate == 44100 || rate == 96000)
            text = $"{rate / 1000.0:0.#} kHz is always sent lossless ({(rate == 44100 ? "1.4" : "3.1")} Mbps). " +
                   "Needs strong 5 GHz Wi-Fi; some phones add a little delay when they convert the rate.";
        else if (kbps == 0)
            text = "Lossless: raw audio, no compression. Needs strong Wi-Fi.";
        else if (rate == 48000)
            text = "48 kHz matches most phones, which gives the lowest delay. The phone app can override these settings.";
        else
            text = "Lower rates save bandwidth but cut high frequencies. The phone app can override these settings.";
        _rateHint.Text = text;
    }

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        // dark title bar (Windows 10 20H1+ / Windows 11)
        int on = 1;
        if (DwmSetWindowAttribute(Handle, 20, ref on, sizeof(int)) != 0)
            DwmSetWindowAttribute(Handle, 19, ref on, sizeof(int));
    }

    void OnActiveClientChanged(string? client)
    {
        if (IsDisposed) return;
        try { BeginInvoke(() => UpdateStatus(client)); } catch { }
    }

    void UpdateStatus(string? client)
    {
        bool on = client != null;
        _statusIcon.Kind = on ? GlyphKind.Speaker : GlyphKind.Wifi;
        _statusIcon.Tint = on ? Theme.Accent : Theme.Muted;
        _title.Text = on ? "STREAMING" : "WAITING";
        _title.ForeColor = on ? Theme.Accent : Theme.Text;
        _sub.Text = on ? client! : "Open StreamBox Audio on your phone and tap this PC.";
        _disconnect.Visible = on;

        string tip = on ? "StreamBox Audio - streaming" : "StreamBox Audio - waiting";
        _tray.Text = tip.Length > 63 ? tip[..63] : tip;
    }

    // ---- window / tray behaviour ----

    protected override void SetVisibleCore(bool value) => base.SetVisibleCore(_allowShow && value);

    void ShowWindow()
    {
        _allowShow = true;
        Show();
        WindowState = FormWindowState.Normal;
        Activate();
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (!_exiting && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            Hide();
            _tray.ShowBalloonTip(2000, "StreamBox Audio", "Still running in the tray.", ToolTipIcon.Info);
        }
        base.OnFormClosing(e);
    }

    void ExitApp()
    {
        _exiting = true;
        _tray.Visible = false;
        _server.Dispose();
        Application.Exit();
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing) _tray.Dispose();
        base.Dispose(disposing);
    }

    // ---- start with Windows ----

    static bool IsStartupEnabled()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath);
            return key?.GetValue(RunValueName) != null;
        }
        catch { return false; }
    }

    static void SetStartupEnabled(bool enabled)
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: true);
            if (key == null) return;
            if (enabled) key.SetValue(RunValueName, $"\"{Application.ExecutablePath}\" --minimized");
            else key.DeleteValue(RunValueName, throwOnMissingValue: false);
        }
        catch { }
    }
}
