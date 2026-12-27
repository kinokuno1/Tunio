using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.UI;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Media.Playback;

namespace Tunio;

/// <summary>
/// Tunio's window, built with native WinUI controls: Mica background, Tunio's own title bar (search in it, the
/// system's minimize / maximize / close on the right), Your Library on the left, the player at the bottom.
/// </summary>
public sealed class MainWindow : Window
{
    private readonly EngineClient _engine = new();
    private readonly PlayerService _player;
    private LibraryData _lib = new();
    private HashSet<string> _offline = new();
    private Dictionary<string, double> _progress = new();
    private JsonObject _settings = new();
    private string _libKey = "";
    private string _engineVersion = "";
    private string _page = "home";
    private readonly Stack<string> _history = new();

    // chrome
    private readonly Grid _root = new();
    private readonly NavigationView _nav = new();
    private readonly ContentControl _content = new() { HorizontalContentAlignment = HorizontalAlignment.Stretch, VerticalContentAlignment = VerticalAlignment.Stretch };
    private readonly AutoSuggestBox _search = new() { PlaceholderText = "Search, or paste a YouTube, Spotify, SoundCloud or TikTok link", QueryIcon = new SymbolIcon(Symbol.Find) };
    private readonly InfoBar _info = new() { IsOpen = false, Severity = InfoBarSeverity.Informational, Margin = new Thickness(16, 8, 16, 0) };
    private readonly Button _back = new() { Content = new FontIcon { Glyph = "\uE72B", FontSize = 14 }, Width = 40, Height = 32, Background = new SolidColorBrush(Colors.Transparent), BorderThickness = new Thickness(0) };

    // player bar
    private readonly Border _barArt = Art(null, 56, 6);
    private readonly TextBlock _barTitle = new() { Text = "Nothing playing", TextTrimming = TextTrimming.CharacterEllipsis, Style = S("BodyStrongTextBlockStyle") };
    private readonly TextBlock _barArtist = new() { Text = "Pick a song to start", TextTrimming = TextTrimming.CharacterEllipsis, Foreground = B("TextFillColorSecondaryBrush") };
    private readonly Button _likeBtn = IconButton("\uEB51", "Like");
    private readonly Button _playBtn = new() { Width = 44, Height = 44, CornerRadius = new CornerRadius(22), Style = S("AccentButtonStyle") };
    private readonly Button _shuffleBtn = IconButton("\uE8B1", "Shuffle");
    private readonly Button _repeatBtn = IconButton("\uE8EE", "Repeat");
    private readonly Slider _seek = new() { Minimum = 0, Maximum = 1, IsThumbToolTipEnabled = false, VerticalAlignment = VerticalAlignment.Center };
    private readonly TextBlock _time = new() { Text = "0:00", Width = 44, TextAlignment = TextAlignment.Right, VerticalAlignment = VerticalAlignment.Center, Style = S("CaptionTextBlockStyle") };
    private readonly TextBlock _total = new() { Text = "0:00", Width = 44, VerticalAlignment = VerticalAlignment.Center, Style = S("CaptionTextBlockStyle") };
    private readonly Slider _volume = new() { Minimum = 0, Maximum = 100, Value = 80, Width = 110, VerticalAlignment = VerticalAlignment.Center };
    private readonly ToggleButton _lyricsBtn = new() { Content = new FontIcon { Glyph = "\uE8BD", FontSize = 16 }, Width = 40, Height = 36 };
    private readonly TextBlock _activity = new() { Style = S("CaptionTextBlockStyle"), Foreground = B("TextFillColorSecondaryBrush"), VerticalAlignment = VerticalAlignment.Center };
    private bool _seeking;
    private readonly Button _cancelBtn = new() { Content = "Cancel", Visibility = Visibility.Collapsed, VerticalAlignment = VerticalAlignment.Center };

    // "Deleted X · Undo": things stay hidden until the timer runs out, then the engine really deletes them.
    private readonly HashSet<string> _hiddenPlaylists = new();
    private readonly HashSet<string> _hiddenOffline = new();
    private readonly HashSet<string> _hiddenEntries = new(); // "playlistId|trackId"
    private readonly Border _undoBar = new() { Visibility = Visibility.Collapsed, VerticalAlignment = VerticalAlignment.Bottom, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(16), CornerRadius = new CornerRadius(10), Padding = new Thickness(16, 10, 10, 10), MinWidth = 380, MaxWidth = 560 };
    private readonly TextBlock _undoText = new() { VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis };
    private readonly ProgressBar _undoTimer = new() { Minimum = 0, Maximum = 1, Value = 1, Margin = new Thickness(0, 8, 6, 0) };
    private Func<Task>? _undoCommit;
    private Action? _undoRevert;
    private DateTime _undoStarted;
    private DispatcherQueueTimer? _undoTick;
    private const double UndoSeconds = 6;

    // lyrics
    private readonly Border _lyricsPanel = new() { Width = 340, Visibility = Visibility.Collapsed, Margin = new Thickness(0, 0, 12, 0), CornerRadius = new CornerRadius(12) };
    private readonly StackPanel _lyricsLines = new() { Spacing = 14, Padding = new Thickness(20, 40, 20, 80) };
    private readonly ScrollViewer _lyricsScroll = new();
    private List<(double time, TextBlock line)> _synced = new();
    private int _activeLine = -1;
    private string? _lyricsFor;

    public MainWindow()
    {
        Title = "Tunio";
        SystemBackdrop = new MicaBackdrop();
        ExtendsContentIntoTitleBar = true;
        AppWindow.TitleBar.PreferredHeightOption = TitleBarHeightOption.Tall;
        try { AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "tunio.ico")); } catch { }
        AppWindow.Resize(new Windows.Graphics.SizeInt32(1180, 760));
        Center();

        _player = new PlayerService(_engine, DispatcherQueue);
        _player.Changed += UpdatePlayer;
        _player.Message += Toast;

        BuildChrome();
        Content = _root;
        Closed += (_, _) =>
        {
            // A delete still waiting for its undo timer is done now, before the engine stops.
            if (_undoCommit is { } commit) { _undoCommit = null; try { Task.Run(commit).Wait(3000); } catch { } }
            _engine.Stop();
        };
        _ = StartAsync();
    }

    private void Center()
    {
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        AppWindow.Move(new Windows.Graphics.PointInt32(area.X + (area.Width - 1180) / 2, area.Y + (area.Height - 760) / 2));
    }

    private async Task StartAsync()
    {
        ShowPage(Loading("Starting Tunio…"));
        try
        {
            await _engine.StartAsync();
            App.Step("engine ready");
            await Poll();
            App.Step("first state read");
            Navigate("home", remember: false);
            App.Step("home shown");
            var timer = DispatcherQueue.CreateTimer();
            timer.Interval = TimeSpan.FromSeconds(2);
            timer.Tick += async (_, _) => await Poll();
            timer.Start();
            var tick = DispatcherQueue.CreateTimer();
            tick.Interval = TimeSpan.FromMilliseconds(250);
            tick.Tick += (_, _) => Tick();
            tick.Start();
        }
        catch (Exception e)
        {
            ShowPage(Note("Tunio couldn't start its engine: " + e.Message));
        }
    }

    // ------------------------------------------------------------------ state from the engine

    private async Task Poll()
    {
        try
        {
            var s = await _engine.Call("state");
            if (s == null) return;
            foreach (var e in s["errors"]?.AsArray() ?? new JsonArray()) Toast(e?.ToString() ?? "");
            _settings = s["settings"] as JsonObject ?? new JsonObject();
            _engineVersion = s["engine"]?.ToString() ?? "";
            _player.Autoplay = _settings["autoplay"]?.GetValue<bool>() ?? true;
            _progress = s["progress"]?.Deserialize<Dictionary<string, double>>(EngineClient.Json) ?? new();
            var key = s["library"]?.ToJsonString() + s["offline"]?.ToJsonString();
            _activity.Text = _progress.Count > 0 ? $"Downloading {_progress.Count} song{(_progress.Count == 1 ? "" : "s")}…" : "";
            if (_settings["video"]?.GetValue<bool>() == true)
            {
                var jobs = (await _engine.Call("video/status"))?["jobs"]?.AsArray();
                var busy = jobs?.FirstOrDefault(j => j?["state"]?.ToString() is "waiting" or "tools" or "working");
                if (busy != null)
                {
                    var pct = busy["state"]?.ToString() == "working" ? $" {(int)((busy["progress"]?.GetValue<double>() ?? 0) * 100)}%" : "…";
                    _activity.Text = (string.IsNullOrEmpty(_activity.Text) ? "" : _activity.Text + "  ·  ") + "Making the video" + pct;
                }
            }
            _cancelBtn.Visibility = string.IsNullOrEmpty(_activity.Text) ? Visibility.Collapsed : Visibility.Visible;
            if (key == _libKey) return;
            _libKey = key;
            _lib = s["library"]?.Deserialize<LibraryData>(EngineClient.Json) ?? new();
            _offline = s["offline"]?.Deserialize<HashSet<string>>(EngineClient.Json) ?? new();
            ApplyHidden();
            ApplyTheme();
            App.Step("rebuilding the sidebar");
            RebuildNav();
            App.Step("sidebar rebuilt");
            if (_page is "home" or "liked" or "downloads" or "recent" || _page.StartsWith("pl:")) Navigate(_page, remember: false);
            UpdatePlayer();
        }
        catch (Exception e) { App.Step("poll failed: " + e.Message); }
    }

    private Task Api(string path, object body) => _engine.Call(path, body).ContinueWith(t =>
    {
        if (t.Exception != null) DispatcherQueue.TryEnqueue(() => Toast(t.Exception.InnerException?.Message ?? "Something went wrong"));
        DispatcherQueue.TryEnqueue(async () => await Poll());
    });

    private void ApplyTheme()
    {
        var t = _settings["winTheme"]?.ToString() ?? "system";
        _root.RequestedTheme = t == "light" ? ElementTheme.Light : t == "dark" ? ElementTheme.Dark : ElementTheme.Default;
    }

    // ------------------------------------------------------------------ window layout

    private void BuildChrome()
    {
        _root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(48) });
        _root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        _root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

        // Title bar: back, the drag area with the logo, search in the middle; Windows draws its buttons on the right.
        var title = new Grid { Padding = new Thickness(8, 0, 0, 0) };
        title.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        title.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(190) });
        title.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        title.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(150) });
        _back.Click += (_, _) => GoBack();
        _back.IsEnabled = false;
        title.Children.Add(_back);
        var drag = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, VerticalAlignment = VerticalAlignment.Center, Padding = new Thickness(8, 0, 0, 0), Background = new SolidColorBrush(Colors.Transparent) };
        try { drag.Children.Add(new Image { Source = new BitmapImage(new Uri(Path.Combine(AppContext.BaseDirectory, "Assets", "logo.png"))), Width = 22, Height = 22 }); } catch { }
        drag.Children.Add(new TextBlock { Text = "Tunio", VerticalAlignment = VerticalAlignment.Center, Style = S("CaptionTextBlockStyle") });
        Grid.SetColumn(drag, 1);
        title.Children.Add(drag);
        _search.MaxWidth = 560;
        _search.VerticalAlignment = VerticalAlignment.Center;
        _search.QuerySubmitted += (_, a) => { if (!string.IsNullOrWhiteSpace(a.QueryText)) Navigate("search:" + a.QueryText.Trim()); };
        Grid.SetColumn(_search, 2);
        title.Children.Add(_search);
        _root.Children.Add(title);
        SetTitleBar(drag);

        // Body: Your Library + page + lyrics.
        _nav.PaneDisplayMode = NavigationViewPaneDisplayMode.Left;
        _nav.IsBackButtonVisible = NavigationViewBackButtonVisible.Collapsed;
        _nav.IsSettingsVisible = true;
        _nav.OpenPaneLength = 250;
        _nav.IsTitleBarAutoPaddingEnabled = false;
        _nav.Loaded += (_, _) => { App.Step("sidebar loaded"); SelectNav(); App.Step("sidebar selected"); };
        _nav.SelectionChanged += (_, a) =>
        {
            if (a.IsSettingsSelected) { if (_page != "settings") Navigate("settings"); return; }
            if (a.SelectedItem is NavigationViewItem { Tag: string tag } && tag != _page) Navigate(tag);
        };
        var body = new Grid();
        body.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        body.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var pageWithInfo = new Grid();
        pageWithInfo.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        pageWithInfo.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        pageWithInfo.Children.Add(_info);
        Grid.SetRow(_content, 1);
        pageWithInfo.Children.Add(_content);
        var undoGrid = new Grid { ColumnSpacing = 12 };
        undoGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        undoGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var undoText = new StackPanel();
        undoText.Children.Add(_undoText);
        undoText.Children.Add(_undoTimer);
        undoGrid.Children.Add(undoText);
        var undoBtn = new Button { Content = "Undo", Style = S("AccentButtonStyle"), VerticalAlignment = VerticalAlignment.Center };
        undoBtn.Click += (_, _) => UndoNow();
        Grid.SetColumn(undoBtn, 1);
        undoGrid.Children.Add(undoBtn);
        _undoBar.Child = undoGrid;
        _undoBar.Background = B("SolidBackgroundFillColorTertiaryBrush");
        _undoBar.BorderBrush = B("CardStrokeColorDefaultBrush");
        _undoBar.BorderThickness = new Thickness(1);
        Grid.SetRow(_undoBar, 1);
        pageWithInfo.Children.Add(_undoBar);
        body.Children.Add(pageWithInfo);
        _lyricsPanel.Background = B("LayerFillColorDefaultBrush");
        _lyricsScroll.Content = _lyricsLines;
        _lyricsPanel.Child = _lyricsScroll;
        Grid.SetColumn(_lyricsPanel, 1);
        body.Children.Add(_lyricsPanel);
        _nav.Content = body;
        Grid.SetRow(_nav, 1);
        _root.Children.Add(_nav);
        RebuildNav();

        var bar = BuildPlayerBar();
        Grid.SetRow(bar, 2);
        _root.Children.Add(bar);
    }

    private void RebuildNav()
    {
        // Unselect first: clearing a NavigationView's items while one is selected can crash WinUI.
        if (_nav.IsLoaded) _nav.SelectedItem = null;
        _nav.MenuItems.Clear();
        _nav.MenuItems.Add(NavItem("Home", "home", new SymbolIcon(Symbol.Home)));
        _nav.MenuItems.Add(NavItem("Search", "search", new SymbolIcon(Symbol.Find)));
        _nav.MenuItems.Add(new NavigationViewItemHeader { Content = "Your Library" });
        _nav.MenuItems.Add(NavItem($"Liked songs", "liked", new FontIcon { Glyph = "\uEB52" }));
        _nav.MenuItems.Add(NavItem($"Downloads", "downloads", new SymbolIcon(Symbol.Download)));
        _nav.MenuItems.Add(NavItem("Recently played", "recent", new FontIcon { Glyph = "\uE81C" }));
        _nav.MenuItems.Add(new NavigationViewItemHeader { Content = "Playlists" });
        foreach (var p in _lib.playlists)
        {
            var item = NavItem(p.name, "pl:" + p.id, new FontIcon { Glyph = "\uE8FD" });
            var menu = new MenuFlyout();
            menu.Items.Add(MenuItem("Play", () => _player.Play(_lib.Get(p.trackIds))));
            menu.Items.Add(MenuItem("Rename", () => _ = AskName("Rename playlist", p.name, n => Api("playlist/rename", new { id = p.id, name = n }))));
            menu.Items.Add(MenuItem("Download all", () => _ = Api("download", new { tracks = _lib.Get(p.trackIds) })));
            menu.Items.Add(new MenuFlyoutSeparator());
            menu.Items.Add(MenuItem("Delete playlist", () =>
            {
                var id = p.id;
                OfferUndo($"Deleted “{p.name}”", () => _hiddenPlaylists.Add(id), () => _hiddenPlaylists.Remove(id),
                    async () => { await _engine.Call("playlist/delete", new { id }); _hiddenPlaylists.Remove(id); });
                if (_page == "pl:" + id) Navigate("home");
            }));
            item.ContextFlyout = menu;
            _nav.MenuItems.Add(item);
        }
        var add = new NavigationViewItem { Content = "New playlist", Icon = new SymbolIcon(Symbol.Add), SelectsOnInvoked = false };
        add.Tapped += (_, _) => _ = AskName("New playlist", "", n => Api("playlist/create", new { name = n, tracks = Array.Empty<Track>() }));
        _nav.MenuItems.Add(add);
        SelectNav();
    }

    private static NavigationViewItem NavItem(string text, string tag, IconElement icon) => new() { Content = text, Tag = tag, Icon = icon };

    private void SelectNav()
    {
        // NavigationView throws if an item is selected before it's on screen: wait for it to load.
        if (!_nav.IsLoaded) return;
        var key = _page.StartsWith("search") ? "search" : _page;
        if (key == "settings") { _nav.SelectedItem = _nav.SettingsItem; return; }
        _nav.SelectedItem = _nav.MenuItems.OfType<NavigationViewItem>().FirstOrDefault(i => (i.Tag as string) == key);
    }

    // ------------------------------------------------------------------ navigation

    private void Navigate(string page, bool remember = true)
    {
        if (remember && page != _page) { _history.Push(_page); _back.IsEnabled = true; }
        _page = page;
        if (page == "search") page = "search:" + (_search.Text ?? "");
        if (page.StartsWith("search:")) ShowPage(SearchPage(page[7..]));
        else if (page == "settings") ShowPage(SettingsPage());
        else if (page == "home") ShowPage(HomePage());
        else ShowPage(CollectionPage(page));
        SelectNav();
    }

    private void GoBack()
    {
        if (_history.Count == 0) return;
        Navigate(_history.Pop(), remember: false);
        _back.IsEnabled = _history.Count > 0;
    }

    private void ShowPage(UIElement e) => _content.Content = e;

    // ------------------------------------------------------------------ pages

    private UIElement HomePage()
    {
        var h = DateTime.Now.Hour;
        var stack = Page(h < 5 ? "Good evening" : h < 12 ? "Good morning" : h < 18 ? "Good afternoon" : "Good evening");
        var tiles = new VariableSizedWrapGrid { Orientation = Orientation.Horizontal, ItemWidth = 250, ItemHeight = 68 };
        tiles.Children.Add(Tile("Liked songs", Art(null, 52, 6, "\uEB52", Windows.UI.Color.FromArgb(255, 0xE0, 0x4E, 0x67)), () => Navigate("liked")));
        tiles.Children.Add(Tile("Downloads", Art(null, 52, 6, "\uE896", Windows.UI.Color.FromArgb(255, 0x2E, 0xA0, 0x84)), () => Navigate("downloads")));
        foreach (var p in _lib.playlists.Take(6)) tiles.Children.Add(Tile(p.name, Art(_lib.Cover(p), 52, 6), () => Navigate("pl:" + p.id)));
        stack.Children.Add(tiles);
        var recent = _lib.Get(_lib.recent);
        if (recent.Count == 0)
        {
            stack.Children.Add(Card(
                new TextBlock { Text = "Welcome to Tunio", Style = S("SubtitleTextBlockStyle") },
                new TextBlock { Text = "Search at the top, or paste a YouTube, Spotify, SoundCloud or TikTok link (songs, playlists and albums). Right-click a song to download it.", TextWrapping = TextWrapping.Wrap, Foreground = B("TextFillColorSecondaryBrush") }));
        }
        else
        {
            stack.Children.Add(new TextBlock { Text = "Recently played", Style = S("SubtitleTextBlockStyle"), Margin = new Thickness(0, 12, 0, 0) });
            var grid = new VariableSizedWrapGrid { Orientation = Orientation.Horizontal, ItemWidth = 176, ItemHeight = 226 };
            for (var i = 0; i < Math.Min(recent.Count, 18); i++) { var at = i; grid.Children.Add(CoverCard(recent[i], () => _player.Play(recent, at))); }
            stack.Children.Add(grid);
        }
        return Scroll(stack);
    }

    private UIElement SearchPage(string q)
    {
        var stack = Page(string.IsNullOrWhiteSpace(q) ? "Search" : "Results");
        _search.Text = q;
        var source = new ComboBox { Items = { "YouTube", "SoundCloud" }, SelectedIndex = _settings["winSearchSource"]?.ToString() == "SOUNDCLOUD" ? 1 : 0, Width = 160 };
        var list = new StackPanel();
        var header = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10 };
        var isLink = q.Contains("http") || q.Contains("spotify:") || q.Contains("youtu.be") || q.Contains("open.spotify.com");
        if (!isLink && !string.IsNullOrWhiteSpace(q)) header.Children.Add(source);
        stack.Children.Add(header);
        stack.Children.Add(list);
        if (string.IsNullOrWhiteSpace(q)) { list.Children.Add(Note("Type a song or an artist at the top, or paste a link.")); return Scroll(stack); }

        async void Run()
        {
            list.Children.Clear();
            list.Children.Add(SkeletonRows(7));
            try
            {
                JsonNode? r = isLink
                    ? await _engine.Call("resolve", new { text = q })
                    : await _engine.Call("search", new { q, source = source.SelectedIndex == 1 ? "SOUNDCLOUD" : "YOUTUBE" });
                var tracks = EngineClient.Tracks(r);
                list.Children.Clear();
                var name = r?["title"]?.ToString();
                if (isLink && tracks.Count > 1)
                {
                    var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Margin = new Thickness(0, 0, 0, 8) };
                    actions.Children.Add(Btn("Play all", () => _player.Play(tracks), accent: true));
                    actions.Children.Add(Btn("Save as playlist", () => _ = Api("playlist/create", new { name = name ?? "Imported", tracks, sourceUrl = r?["sourceUrl"]?.ToString() ?? q, cover = r?["cover"]?.ToString() })));
                    actions.Children.Add(new TextBlock { Text = $"{name} · {tracks.Count} songs", VerticalAlignment = VerticalAlignment.Center, Foreground = B("TextFillColorSecondaryBrush") });
                    list.Children.Add(actions);
                }
                if (tracks.Count == 0) list.Children.Add(Note("No results."));
                list.Children.Add(TrackList(tracks));
            }
            catch (Exception e)
            {
                list.Children.Clear();
                list.Children.Add(Note(e.Message));
            }
        }
        source.SelectionChanged += (_, _) => Run();
        Run();
        return Scroll(stack);
    }

    private UIElement CollectionPage(string page)
    {
        string title;
        List<Track> tracks;
        Border art;
        string? pid = null;
        switch (page)
        {
            case "liked": title = "Liked songs"; tracks = _lib.Get(_lib.liked); art = Art(null, 160, 10, "\uEB52", Windows.UI.Color.FromArgb(255, 0xE0, 0x4E, 0x67)); break;
            case "downloads": title = "Downloads"; tracks = _lib.tracks.Values.Where(t => _offline.Contains(t.id)).OrderBy(t => t.title).ToList(); art = Art(null, 160, 10, "\uE896", Windows.UI.Color.FromArgb(255, 0x2E, 0xA0, 0x84)); break;
            case "recent": title = "Recently played"; tracks = _lib.Get(_lib.recent); art = Art(null, 160, 10, "\uE81C", Windows.UI.Color.FromArgb(255, 0xE8, 0x9A, 0x3C)); break;
            default:
                var p = _lib.playlists.FirstOrDefault(x => "pl:" + x.id == page);
                if (p == null) return HomePage();
                pid = p.id; title = p.name; tracks = _lib.Get(p.trackIds); art = Art(_lib.Cover(p), 160, 10);
                break;
        }
        var stack = new StackPanel { Spacing = 16, Padding = new Thickness(28, 20, 28, 28) };
        var head = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 20 };
        head.Children.Add(art);
        var meta = new StackPanel { VerticalAlignment = VerticalAlignment.Bottom, Spacing = 4 };
        meta.Children.Add(new TextBlock { Text = pid != null ? "Playlist" : "Collection", Style = S("CaptionTextBlockStyle"), Foreground = B("TextFillColorSecondaryBrush") });
        meta.Children.Add(new TextBlock { Text = title, Style = S("TitleLargeTextBlockStyle"), TextWrapping = TextWrapping.Wrap });
        var total = tracks.Sum(t => t.durationSec);
        meta.Children.Add(new TextBlock { Text = $"{tracks.Count} songs" + (total > 0 ? $" · {total / 60} min" : ""), Foreground = B("TextFillColorSecondaryBrush") });
        head.Children.Add(meta);
        stack.Children.Add(head);
        var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        actions.Children.Add(Btn("Play", () => _player.Play(tracks), accent: true, glyph: "\uE768"));
        actions.Children.Add(Btn("Shuffle", () => _player.Play(tracks, new Random().Next(Math.Max(1, tracks.Count)), shuffled: true), glyph: "\uE8B1"));
        var missing = tracks.Where(t => !_offline.Contains(t.id)).ToList();
        if (page != "downloads" && tracks.Count > 0)
            actions.Children.Add(missing.Count == 0
                ? new TextBlock { Text = "✓ Downloaded", VerticalAlignment = VerticalAlignment.Center, Foreground = B("TextFillColorSecondaryBrush") }
                : Btn($"Download {missing.Count}", () => _ = Api("download", new { tracks = missing }), glyph: "\uE896"));
        if (page == "downloads") actions.Children.Add(Btn("Open folder", () => _ = Api("open-folder", new { }), glyph: "\uE838"));
        stack.Children.Add(actions);
        stack.Children.Add(tracks.Count == 0
            ? Note(page == "liked" ? "Songs you like show up here: right-click a song › Save to Liked songs."
                : page == "downloads" ? "Right-click a song › Download to keep it on this PC."
                : "Empty for now. Right-click a song › Add to playlist.")
            : TrackList(tracks, pid));
        return Scroll(stack);
    }

    private UIElement SettingsPage()
    {
        var stack = Page("Settings");
        bool Flag(string k, bool d = false) => _settings[k]?.GetValue<bool>() ?? d;
        string Str(string k, string d = "") => _settings[k]?.ToString() ?? d;
        void Set(string k, object v) => _ = Api("settings", new Dictionary<string, object> { [k] = v });

        var autoplay = new ToggleSwitch { Header = "Autoplay: when your music ends, keep playing similar songs", IsOn = Flag("autoplay", true) };
        autoplay.Toggled += (_, _) => Set("autoplay", autoplay.IsOn);
        stack.Children.Add(Card(new TextBlock { Text = "Playback", Style = S("SubtitleTextBlockStyle") }, autoplay));

        var theme = new RadioButtons { Header = "Theme", Items = { "Use Windows' setting", "Dark", "Light" } };
        theme.SelectedIndex = Str("winTheme", "system") switch { "dark" => 1, "light" => 2, _ => 0 };
        theme.SelectionChanged += (_, _) => { var v = theme.SelectedIndex switch { 1 => "dark", 2 => "light", _ => "system" }; _settings["winTheme"] = v; ApplyTheme(); Set("winTheme", v); };
        stack.Children.Add(Card(new TextBlock { Text = "Appearance", Style = S("SubtitleTextBlockStyle") }, theme,
            new TextBlock { Text = "The accent colour follows Windows (Settings › Personalization › Colors).", Style = S("CaptionTextBlockStyle"), Foreground = B("TextFillColorSecondaryBrush") }));

        var storage = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        storage.Children.Add(Btn("Open downloads folder", () => _ = Api("open-folder", new { }), glyph: "\uE838"));
        storage.Children.Add(Btn("Clear cache", () => { _ = Api("cache/clear", new { }); Toast("Cache cleared"); }, glyph: "\uE74D"));
        stack.Children.Add(Card(new TextBlock { Text = "Storage", Style = S("SubtitleTextBlockStyle") },
            new TextBlock { Text = $"{_offline.Count} songs downloaded.", Foreground = B("TextFillColorSecondaryBrush") }, storage));

        // Advanced: the technical things, folded away.
        var adv = new StackPanel { Spacing = 12 };
        var video = new ToggleSwitch { Header = "Video mode: add “Download video” to songs (saved in Videos › Tunio)", IsOn = Flag("video") };
        video.Toggled += (_, _) => Set("video", video.IsOn);
        var res = new ComboBox { Header = "Resolution", Items = { "360", "480", "720", "1080", "1440", "2160" }, Width = 160 };
        res.SelectedItem = (_settings["videoHeight"]?.ToString() ?? "720");
        res.SelectionChanged += (_, _) => { if (res.SelectedItem is string h) Set("videoHeight", int.Parse(h)); };
        adv.Children.Add(Card(new TextBlock { Text = "Video mode", Style = S("SubtitleTextBlockStyle") }, video, res));
        var discord = new ToggleSwitch { Header = "Discord bot mode: “Play on Discord” on songs", IsOn = Flag("discord") };
        discord.Toggled += (_, _) => Set("discord", discord.IsOn);
        var dUrl = new TextBox { Header = "Bot address (type /tunio in Discord)", Text = Str("discordUrl"), PlaceholderText = "http://192.168.1.20:8686" };
        var dKey = new PasswordBox { Header = "Key", Password = Str("discordKey") };
        adv.Children.Add(Card(new TextBlock { Text = "Discord", Style = S("SubtitleTextBlockStyle") }, discord, dUrl, dKey,
            Btn("Save", () => { Set("discordUrl", dUrl.Text.Trim()); Set("discordKey", dKey.Password.Trim()); Toast("Saved"); })));
        var cmd = new TextBox { Text = "curl -fsSL https://github.com/kinokuno1/Tunio/releases/download/tunio-latest/install-tunio-server.sh | sudo bash", IsReadOnly = true, FontFamily = new FontFamily("Consolas") };
        adv.Children.Add(Card(new TextBlock { Text = "Home server", Style = S("SubtitleTextBlockStyle") },
            new TextBlock { Text = "A Raspberry Pi that keeps every song your phones play so they start instantly, and hosts Jams. On the Pi, run:", TextWrapping = TextWrapping.Wrap, Foreground = B("TextFillColorSecondaryBrush") }, cmd));
        adv.Children.Add(Card(new TextBlock { Text = "Engine", Style = S("SubtitleTextBlockStyle") },
            new TextBlock { Text = "yt-dlp " + _engineVersion, Foreground = B("TextFillColorSecondaryBrush") }));
        stack.Children.Add(new Expander { Header = "Advanced settings", Content = adv, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch, Margin = new Thickness(0, 12, 0, 0) });
        stack.Children.Add(new TextBlock { Text = "Tunio for Windows", HorizontalAlignment = HorizontalAlignment.Center, Style = S("CaptionTextBlockStyle"), Foreground = B("TextFillColorTertiaryBrush"), Margin = new Thickness(0, 12, 0, 0) });
        return Scroll(stack);
    }

    // ------------------------------------------------------------------ songs

    private UIElement TrackList(List<Track> tracks, string? playlistId = null)
    {
        var list = new StackPanel();
        for (var i = 0; i < tracks.Count; i++) list.Children.Add(TrackRow(tracks, i, playlistId));
        return list;
    }

    private UIElement TrackRow(List<Track> tracks, int i, string? playlistId)
    {
        var t = tracks[i];
        var row = new Grid { Padding = new Thickness(8, 4, 8, 4), CornerRadius = new CornerRadius(6), Background = new SolidColorBrush(Colors.Transparent) };
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(36) });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(52) });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(60) });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(40) });
        var current = _player.Current?.id == t.id;
        var num = new TextBlock { Text = current ? "♪" : (i + 1).ToString(), VerticalAlignment = VerticalAlignment.Center, Foreground = current ? B("AccentTextFillColorPrimaryBrush") : B("TextFillColorTertiaryBrush") };
        row.Children.Add(num);
        var art = Art(t.thumbnail, 40, 4);
        Grid.SetColumn(art, 1);
        row.Children.Add(art);
        var names = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        names.Children.Add(new TextBlock { Text = t.title, TextTrimming = TextTrimming.CharacterEllipsis, Foreground = current ? B("AccentTextFillColorPrimaryBrush") : B("TextFillColorPrimaryBrush") });
        var sub = (_offline.Contains(t.id) ? "⬇ " : "") + (string.IsNullOrEmpty(t.artist) ? t.source : t.artist);
        names.Children.Add(new TextBlock { Text = sub, TextTrimming = TextTrimming.CharacterEllipsis, Style = S("CaptionTextBlockStyle"), Foreground = B("TextFillColorSecondaryBrush") });
        Grid.SetColumn(names, 2);
        row.Children.Add(names);
        var dur = new TextBlock { Text = t.Duration, VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Right, Foreground = B("TextFillColorTertiaryBrush") };
        Grid.SetColumn(dur, 3);
        row.Children.Add(dur);
        var menu = TrackMenu(t, playlistId);
        var more = IconButton("\uE712", "More");
        more.Flyout = menu;
        more.Opacity = 0;
        Grid.SetColumn(more, 4);
        row.Children.Add(more);
        row.ContextFlyout = menu;
        row.PointerEntered += (_, _) => { row.Background = B("SubtleFillColorSecondaryBrush"); more.Opacity = 1; };
        row.PointerExited += (_, _) => { row.Background = new SolidColorBrush(Colors.Transparent); more.Opacity = 0; };
        row.DoubleTapped += (_, _) => _player.Play(tracks, i);
        return row;
    }

    private MenuFlyout TrackMenu(Track t, string? playlistId)
    {
        var m = new MenuFlyout();
        m.Items.Add(MenuItem("Play", () => _player.Play(new List<Track> { t })));
        m.Items.Add(MenuItem("Play next", () => _player.PlayNext(t)));
        m.Items.Add(MenuItem("Add to queue", () => _player.AddToQueue(t)));
        m.Items.Add(new MenuFlyoutSeparator());
        var liked = _lib.liked.Contains(t.id);
        m.Items.Add(MenuItem(liked ? "Remove from Liked songs" : "Save to Liked songs", () => _ = Api("like", new { track = t })));
        var add = new MenuFlyoutSubItem { Text = "Add to playlist" };
        foreach (var p in _lib.playlists) add.Items.Add(MenuItem(p.name, () => _ = Api("playlist/add", new { id = p.id, tracks = new[] { t } })));
        add.Items.Add(new MenuFlyoutSeparator());
        add.Items.Add(MenuItem("New playlist", () => _ = AskName("New playlist", t.title, n => Api("playlist/create", new { name = n, tracks = new[] { t } }))));
        m.Items.Add(add);
        m.Items.Add(_offline.Contains(t.id)
            ? MenuItem("Remove download", () => OfferUndo($"Removed the download of “{t.title}”", () => _hiddenOffline.Add(t.id), () => _hiddenOffline.Remove(t.id),
                async () => { await _engine.Call("download/remove", new { track = t }); _hiddenOffline.Remove(t.id); }))
            : MenuItem("Download", () => _ = Api("download", new { tracks = new[] { t } })));
        if (_settings["video"]?.GetValue<bool>() == true)
            m.Items.Add(MenuItem($"Download video ({_settings["videoHeight"]?.ToString() ?? "720"}p)", () => { _ = Api("video/download", new { track = t }); Toast($"Downloading the video of “{t.title}”…"); }));
        if (_settings["discord"]?.GetValue<bool>() == true && !string.IsNullOrEmpty(_settings["discordUrl"]?.ToString()))
            m.Items.Add(MenuItem("Play on Discord", () => { _ = Api("discord/command", new { command = "pl", options = new { song = (t.source == "SPOTIFY" ? t.matchedUrl : t.url) ?? $"{t.artist} - {t.title}" } }); Toast($"Sent “{t.title}” to Discord"); }));
        if (playlistId != null)
        {
            m.Items.Add(new MenuFlyoutSeparator());
            var pl = _lib.playlists.FirstOrDefault(x => x.id == playlistId)?.name ?? "the playlist";
            m.Items.Add(MenuItem("Remove from this playlist", () => OfferUndo($"Removed “{t.title}” from “{pl}”",
                () => _hiddenEntries.Add(playlistId + "|" + t.id), () => _hiddenEntries.Remove(playlistId + "|" + t.id),
                async () => { await _engine.Call("playlist/remove", new { id = playlistId, trackId = t.id }); _hiddenEntries.Remove(playlistId + "|" + t.id); })));
        }
        return m;
    }

    // ------------------------------------------------------------------ player bar

    private FrameworkElement BuildPlayerBar()
    {
        var bar = new Grid { Padding = new Thickness(16, 10, 16, 12), ColumnSpacing = 16, Background = B("LayerOnMicaBaseAltFillColorDefaultBrush") };
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(2, GridUnitType.Star), MaxWidth = 640 });
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

        var left = new Grid { ColumnSpacing = 12 };
        left.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        left.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        left.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        left.Children.Add(_barArt);
        var names = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        names.Children.Add(_barTitle);
        names.Children.Add(_barArtist);
        Grid.SetColumn(names, 1);
        left.Children.Add(names);
        _likeBtn.Click += (_, _) => { if (_player.Current is { } t) _ = Api("like", new { track = t }); };
        Grid.SetColumn(_likeBtn, 2);
        left.Children.Add(_likeBtn);
        bar.Children.Add(left);

        var center = new StackPanel { Spacing = 4, VerticalAlignment = VerticalAlignment.Center };
        var controls = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, HorizontalAlignment = HorizontalAlignment.Center };
        var prev = IconButton("\uE892", "Previous");
        var next = IconButton("\uE893", "Next");
        _shuffleBtn.Click += (_, _) => _player.ToggleShuffle();
        prev.Click += (_, _) => _player.Previous();
        _playBtn.Click += (_, _) => _player.Toggle();
        next.Click += (_, _) => _player.Next();
        _repeatBtn.Click += (_, _) => _player.CycleRepeat();
        controls.Children.Add(_shuffleBtn);
        controls.Children.Add(prev);
        controls.Children.Add(_playBtn);
        controls.Children.Add(next);
        controls.Children.Add(_repeatBtn);
        center.Children.Add(controls);
        var progress = new Grid { ColumnSpacing = 8 };
        progress.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        progress.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        progress.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        progress.Children.Add(_time);
        Grid.SetColumn(_seek, 1);
        progress.Children.Add(_seek);
        Grid.SetColumn(_total, 2);
        progress.Children.Add(_total);
        _seek.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler((_, _) => _seeking = true), true);
        _seek.AddHandler(UIElement.PointerReleasedEvent, new PointerEventHandler((_, _) => { _player.Seek(_seek.Value); _seeking = false; }), true);
        _seek.AddHandler(UIElement.PointerCaptureLostEvent, new PointerEventHandler((_, _) => { if (_seeking) { _player.Seek(_seek.Value); _seeking = false; } }), true);
        center.Children.Add(progress);
        Grid.SetColumn(center, 1);
        bar.Children.Add(center);

        var right = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center };
        right.Children.Add(_activity);
        _cancelBtn.Click += (_, _) => { _ = Api("download/cancel", new { }); _ = Api("video/cancel", new { }); Toast("Downloads cancelled"); };
        right.Children.Add(_cancelBtn);
        ToolTipService.SetToolTip(_lyricsBtn, "Lyrics");
        _lyricsBtn.Click += (_, _) => { _lyricsPanel.Visibility = _lyricsBtn.IsChecked == true ? Visibility.Visible : Visibility.Collapsed; _ = LoadLyrics(); };
        right.Children.Add(_lyricsBtn);
        right.Children.Add(new FontIcon { Glyph = "\uE767", FontSize = 16 });
        _volume.ValueChanged += (_, e) => _player.Media.Volume = e.NewValue / 100.0;
        _player.Media.Volume = 0.8;
        right.Children.Add(_volume);
        Grid.SetColumn(right, 2);
        bar.Children.Add(right);
        UpdatePlayer();
        return bar;
    }

    private void UpdatePlayer()
    {
        var t = _player.Current;
        _barTitle.Text = t?.title ?? "Nothing playing";
        _barArtist.Text = t == null ? "Pick a song to start" : _player.Loading ? "Loading…" : t.artist;
        SetArt(_barArt, t?.thumbnail);
        if (_player.Loading)
        {
            if (_playBtn.Content is not FontIcon { Tag: "loading" })
            {
                var pulsing = new FontIcon { Glyph = "\uE768", FontSize = 16, Tag = "loading" }; // play icon breathing while the song gets ready
                Breathe(pulsing, 0.3);
                _playBtn.Content = pulsing;
            }
        }
        else _playBtn.Content = new FontIcon { Glyph = _player.Playing ? "\uE769" : "\uE768", FontSize = 16 };
        _playBtn.IsEnabled = t != null;
        var liked = t != null && _lib.liked.Contains(t.id);
        _likeBtn.Content = new FontIcon { Glyph = liked ? "\uEB52" : "\uEB51", FontSize = 16, Foreground = liked ? B("AccentTextFillColorPrimaryBrush") : B("TextFillColorSecondaryBrush") };
        _shuffleBtn.Foreground = _player.Shuffle ? B("AccentTextFillColorPrimaryBrush") : B("TextFillColorSecondaryBrush");
        _repeatBtn.Content = new FontIcon { Glyph = _player.RepeatMode == PlayerService.Repeat.One ? "\uE8ED" : "\uE8EE", FontSize = 16 };
        _repeatBtn.Foreground = _player.RepeatMode != PlayerService.Repeat.Off ? B("AccentTextFillColorPrimaryBrush") : B("TextFillColorSecondaryBrush");
        if (_lyricsPanel.Visibility == Visibility.Visible && t?.id != _lyricsFor) _ = LoadLyrics();
    }

    private void Tick()
    {
        var d = _player.Duration;
        if (!_seeking)
        {
            _seek.Maximum = Math.Max(1, d);
            _seek.Value = Math.Min(_player.Position, _seek.Maximum);
        }
        _time.Text = Fmt.Time(_seeking ? _seek.Value : _player.Position);
        _total.Text = Fmt.Time(d);
        HighlightLyric();
    }

    // ------------------------------------------------------------------ lyrics

    private async Task LoadLyrics()
    {
        var t = _player.Current;
        _lyricsFor = t?.id;
        _synced.Clear();
        _activeLine = -1;
        _lyricsLines.Children.Clear();
        if (t == null) { _lyricsLines.Children.Add(Note("Play a song to see its lyrics.")); return; }
        _lyricsLines.Children.Add(LyricsSkeleton());
        try
        {
            var r = await _engine.Call("lyrics", new { track = t });
            if (_lyricsFor != t.id) return;
            _lyricsLines.Children.Clear();
            if (r?["synced"] is JsonArray lines && lines.Count > 0)
            {
                foreach (var l in lines)
                {
                    var time = l?[0]?.GetValue<double>() ?? 0;
                    var text = l?[1]?.ToString() ?? "";
                    var tb = new TextBlock { Text = string.IsNullOrEmpty(text) ? "♪" : text, FontSize = 20, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, TextWrapping = TextWrapping.Wrap, Foreground = B("TextFillColorTertiaryBrush") };
                    var at = time;
                    tb.Tapped += (_, _) => _player.Seek(at);
                    _synced.Add((time, tb));
                    _lyricsLines.Children.Add(tb);
                }
            }
            else if (r?["plain"]?.ToString() is { Length: > 0 } plain)
                _lyricsLines.Children.Add(new TextBlock { Text = plain, TextWrapping = TextWrapping.Wrap, FontSize = 15, Foreground = B("TextFillColorSecondaryBrush") });
            else
                _lyricsLines.Children.Add(Note(r?["instrumental"]?.GetValue<bool>() == true ? "Instrumental: no lyrics." : "No lyrics found for this song."));
        }
        catch (Exception e)
        {
            _lyricsLines.Children.Clear();
            _lyricsLines.Children.Add(Note(e.Message));
        }
    }

    private void HighlightLyric()
    {
        if (_synced.Count == 0 || _lyricsPanel.Visibility != Visibility.Visible) return;
        var pos = _player.Position + 0.25;
        var i = _synced.FindLastIndex(l => l.time <= pos);
        if (i == _activeLine) return;
        if (_activeLine >= 0 && _activeLine < _synced.Count) _synced[_activeLine].line.Foreground = B("TextFillColorTertiaryBrush");
        _activeLine = i;
        if (i < 0) return;
        var line = _synced[i].line;
        line.Foreground = B("TextFillColorPrimaryBrush");
        var y = line.TransformToVisual(_lyricsLines).TransformPoint(new Windows.Foundation.Point(0, 0)).Y;
        _lyricsScroll.ChangeView(null, Math.Max(0, y - _lyricsScroll.ViewportHeight / 2 + 20), null, false);
    }

    // ------------------------------------------------------------------ small building blocks

    private static Style? S(string key) => Find(key) as Style;

    /// <summary>A theme colour (WinUI keeps those in theme dictionaries, which a plain lookup doesn't search).</summary>
    private static Brush B(string key) => Find(key) as Brush ?? new SolidColorBrush(Colors.Gray);

    private static object? Find(string key)
    {
        var res = Application.Current.Resources;
        if (res.TryGetValue(key, out var v)) return v;
        foreach (var d in res.MergedDictionaries)
        {
            if (d.TryGetValue(key, out v)) return v;
            foreach (var theme in new[] { "Dark", "Default" })
                if (d.ThemeDictionaries.TryGetValue(theme, out var td) && td is ResourceDictionary rd && rd.TryGetValue(key, out v)) return v;
        }
        return null;
    }

    private static StackPanel Page(string title)
    {
        var s = new StackPanel { Spacing = 16, Padding = new Thickness(28, 20, 28, 28) };
        s.Children.Add(new TextBlock { Text = title, Style = S("TitleLargeTextBlockStyle") });
        return s;
    }

    private static ScrollViewer Scroll(UIElement e) => new() { Content = e, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };

    /// <summary>A page-shaped placeholder (title, songs) while Tunio starts, instead of a spinner.</summary>
    private static UIElement Loading(string text)
    {
        var s = new StackPanel { Spacing = 10, Padding = new Thickness(36, 28, 36, 0) };
        s.Children.Add(new TextBlock { Text = text, Foreground = B("TextFillColorSecondaryBrush"), Margin = new Thickness(0, 0, 0, 6) });
        s.Children.Add(Bone(260, 30, 6));
        s.Children.Add(SkeletonRows(8));
        return s;
    }

    // "Phantom" layouts: grey shapes in the layout of what's coming, gently breathing, instead of spinners.

    /// <summary>One grey shape that breathes.</summary>
    private static Border Bone(double width, double height, double radius = 4)
    {
        var b = new Border
        {
            Width = width, Height = height, CornerRadius = new CornerRadius(radius), HorizontalAlignment = HorizontalAlignment.Left,
            Background = new SolidColorBrush(Windows.UI.Color.FromArgb(0x1F, 0xFF, 0xFF, 0xFF)),
        };
        Breathe(b);
        return b;
    }

    /// <summary>Fades the element in and out forever (from when it's shown).</summary>
    private static void Breathe(UIElement e, double low = 0.35)
    {
        var anim = new Microsoft.UI.Xaml.Media.Animation.DoubleAnimation
        {
            From = 1, To = low, Duration = TimeSpan.FromMilliseconds(800), AutoReverse = true,
            RepeatBehavior = Microsoft.UI.Xaml.Media.Animation.RepeatBehavior.Forever,
            EasingFunction = new Microsoft.UI.Xaml.Media.Animation.SineEase(),
        };
        var sb = new Microsoft.UI.Xaml.Media.Animation.Storyboard();
        Microsoft.UI.Xaml.Media.Animation.Storyboard.SetTarget(anim, e);
        Microsoft.UI.Xaml.Media.Animation.Storyboard.SetTargetProperty(anim, "Opacity");
        sb.Children.Add(anim);
        if (e is FrameworkElement fe)
        {
            fe.Loaded += (_, _) => sb.Begin();
            fe.Unloaded += (_, _) => sb.Stop();
        }
    }

    private static readonly int[] SkTitle = { 260, 190, 320, 220, 290, 170, 240 };
    private static readonly int[] SkSub = { 120, 160, 90, 140, 110, 150, 130 };

    /// <summary>The shape of a list of songs: cover, title, artist.</summary>
    private static StackPanel SkeletonRows(int count)
    {
        var list = new StackPanel { Spacing = 10, Margin = new Thickness(0, 12, 0, 0) };
        for (var i = 0; i < count; i++)
        {
            var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12, Opacity = 1 - i * 0.08 };
            row.Children.Add(Bone(40, 40, 4));
            var text = new StackPanel { Spacing = 7, VerticalAlignment = VerticalAlignment.Center };
            text.Children.Add(Bone(SkTitle[i % 7], 12));
            text.Children.Add(Bone(SkSub[i % 7], 9));
            row.Children.Add(text);
            list.Children.Add(row);
        }
        return list;
    }

    /// <summary>The shape of lyrics: lines of different lengths.</summary>
    private static StackPanel LyricsSkeleton()
    {
        var s = new StackPanel { Spacing = 16, Margin = new Thickness(0, 16, 0, 0) };
        double[] widths = { 230, 170, 250, 150, 210, 165, 240, 130 };
        for (var i = 0; i < widths.Length; i++) { var b = Bone(widths[i], 18, 6); b.Opacity = i == 0 ? 1 : 0.9 - i * 0.08; s.Children.Add(b); }
        return s;
    }

    private static TextBlock Note(string text) => new() { Text = text, TextWrapping = TextWrapping.Wrap, Foreground = B("TextFillColorSecondaryBrush"), Margin = new Thickness(0, 8, 0, 8) };

    private static Border Card(params UIElement[] children)
    {
        var s = new StackPanel { Spacing = 10 };
        foreach (var c in children) s.Children.Add(c);
        return new Border
        {
            Child = s, Padding = new Thickness(18), CornerRadius = new CornerRadius(8), MaxWidth = 760, HorizontalAlignment = HorizontalAlignment.Left,
            Background = B("CardBackgroundFillColorDefaultBrush"), BorderBrush = B("CardStrokeColorDefaultBrush"), BorderThickness = new Thickness(1),
        };
    }

    private static Button IconButton(string glyph, string tip)
    {
        var b = new Button { Content = new FontIcon { Glyph = glyph, FontSize = 16 }, Width = 38, Height = 36, Padding = new Thickness(0), Background = new SolidColorBrush(Colors.Transparent), BorderThickness = new Thickness(0) };
        ToolTipService.SetToolTip(b, tip);
        return b;
    }

    private static Button Btn(string text, Action click, bool accent = false, string? glyph = null)
    {
        object content = text;
        if (glyph != null)
        {
            var sp = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            sp.Children.Add(new FontIcon { Glyph = glyph, FontSize = 14 });
            sp.Children.Add(new TextBlock { Text = text });
            content = sp;
        }
        var b = new Button { Content = content };
        if (accent) b.Style = S("AccentButtonStyle");
        b.Click += (_, _) => click();
        return b;
    }

    private static MenuFlyoutItem MenuItem(string text, Action click)
    {
        var i = new MenuFlyoutItem { Text = text };
        i.Click += (_, _) => click();
        return i;
    }

    /// <summary>A cover, or a coloured tile with an icon.</summary>
    private static Border Art(string? url, double size, double corner, string glyph = "\uE8D6", Windows.UI.Color? tint = null)
    {
        var b = new Border { Width = size, Height = size, CornerRadius = new CornerRadius(corner) };
        b.Background = tint is { } c ? new SolidColorBrush(c) : B("CardBackgroundFillColorSecondaryBrush");
        b.Child = new FontIcon { Glyph = glyph, FontSize = size * 0.38, Foreground = new SolidColorBrush(Colors.White) };
        SetArt(b, url);
        return b;
    }

    private static void SetArt(Border b, string? url)
    {
        if (Uri.TryCreate(url, UriKind.Absolute, out var u))
        {
            b.Background = new ImageBrush { ImageSource = new BitmapImage(u), Stretch = Stretch.UniformToFill };
            b.Child = null;
        }
        else if (b.Background is ImageBrush)
        {
            b.Background = B("CardBackgroundFillColorSecondaryBrush");
            b.Child = new FontIcon { Glyph = "\uE8D6", FontSize = b.Width * 0.38 };
        }
    }

    private static UIElement Tile(string text, Border art, Action click)
    {
        var g = new Grid { ColumnSpacing = 12, Padding = new Thickness(6), Margin = new Thickness(0, 0, 10, 10), CornerRadius = new CornerRadius(8), Background = B("CardBackgroundFillColorDefaultBrush") };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.Children.Add(art);
        var tb = new TextBlock { Text = text, VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis, Style = S("BodyStrongTextBlockStyle") };
        Grid.SetColumn(tb, 1);
        g.Children.Add(tb);
        g.PointerEntered += (_, _) => g.Background = B("CardBackgroundFillColorSecondaryBrush");
        g.PointerExited += (_, _) => g.Background = B("CardBackgroundFillColorDefaultBrush");
        g.Tapped += (_, _) => click();
        return g;
    }

    private UIElement CoverCard(Track t, Action play)
    {
        var s = new StackPanel { Spacing = 6, Padding = new Thickness(8), Margin = new Thickness(0, 0, 8, 8), CornerRadius = new CornerRadius(10), Background = new SolidColorBrush(Colors.Transparent) };
        s.Children.Add(Art(t.thumbnail, 150, 8));
        s.Children.Add(new TextBlock { Text = t.title, TextTrimming = TextTrimming.CharacterEllipsis, Style = S("BodyStrongTextBlockStyle") });
        s.Children.Add(new TextBlock { Text = t.artist, TextTrimming = TextTrimming.CharacterEllipsis, Style = S("CaptionTextBlockStyle"), Foreground = B("TextFillColorSecondaryBrush") });
        s.PointerEntered += (_, _) => s.Background = B("SubtleFillColorSecondaryBrush");
        s.PointerExited += (_, _) => s.Background = new SolidColorBrush(Colors.Transparent);
        s.Tapped += (_, _) => play();
        s.ContextFlyout = TrackMenu(t, null);
        return s;
    }

    private void ApplyHidden()
    {
        _lib.playlists.RemoveAll(p => _hiddenPlaylists.Contains(p.id));
        foreach (var p in _lib.playlists) p.trackIds.RemoveAll(t => _hiddenEntries.Contains(p.id + "|" + t));
        _offline.ExceptWith(_hiddenOffline);
    }

    /// <summary>Hides the thing now, shows "… · Undo" with a shrinking bar, and really deletes it when time is up.</summary>
    private void OfferUndo(string message, Action hide, Action revert, Func<Task> commit)
    {
        FinishUndo();
        hide();
        ReloadLibrary();
        _undoText.Text = message;
        _undoRevert = revert;
        _undoCommit = commit;
        _undoStarted = DateTime.Now;
        _undoTimer.Value = 1;
        _undoBar.Visibility = Visibility.Visible;
        if (_undoTick == null)
        {
            _undoTick = DispatcherQueue.CreateTimer();
            _undoTick.Interval = TimeSpan.FromMilliseconds(40);
            _undoTick.Tick += (_, _) =>
            {
                var left = 1 - (DateTime.Now - _undoStarted).TotalSeconds / UndoSeconds;
                _undoTimer.Value = Math.Max(0, left);
                if (left <= 0) FinishUndo();
            };
        }
        _undoTick.Start();
    }

    private void FinishUndo()
    {
        var commit = _undoCommit;
        if (commit == null) return;
        _undoCommit = null;
        _undoRevert = null;
        _undoTick?.Stop();
        _undoBar.Visibility = Visibility.Collapsed;
        _ = commit().ContinueWith(t => DispatcherQueue.TryEnqueue(() =>
        {
            if (t.Exception != null) Toast(t.Exception.InnerException?.Message ?? "Couldn't delete it");
            ReloadLibrary();
        }));
    }

    private void UndoNow()
    {
        var revert = _undoRevert;
        _undoCommit = null;
        _undoRevert = null;
        _undoTick?.Stop();
        _undoBar.Visibility = Visibility.Collapsed;
        revert?.Invoke();
        ReloadLibrary();
    }

    /// <summary>Reads the library again (with what's hidden filtered out) and redraws.</summary>
    private void ReloadLibrary()
    {
        _libKey = "";
        DispatcherQueue.TryEnqueue(async () => await Poll());
    }

    private void Toast(string message)
    {
        if (string.IsNullOrWhiteSpace(message)) return;
        _info.Message = message;
        _info.IsOpen = true;
        var timer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromSeconds(5);
        timer.IsRepeating = false;
        timer.Tick += (_, _) => { if (_info.Message == message) _info.IsOpen = false; };
        timer.Start();
    }

    private async Task AskName(string title, string initial, Func<string, Task> done)
    {
        var box = new TextBox { Text = initial, PlaceholderText = "Name" };
        var dialog = new ContentDialog { Title = title, Content = box, PrimaryButtonText = "Save", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Primary, XamlRoot = _root.XamlRoot };
        if (await dialog.ShowAsync() == ContentDialogResult.Primary && !string.IsNullOrWhiteSpace(box.Text)) await done(box.Text.Trim());
    }
}
