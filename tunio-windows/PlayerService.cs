using Microsoft.UI.Dispatching;
using Windows.Media;
using Windows.Media.Core;
using Windows.Media.Playback;
using Windows.Storage.Streams;

namespace Tunio;

/// <summary>
/// Plays the queue with Windows' own media player: media keys, the volume flyout and the lock screen show the song.
/// Audio comes from the engine (downloaded songs from disk, others streamed while they download).
/// </summary>
public sealed class PlayerService
{
    public enum Repeat { Off, All, One }

    private readonly EngineClient _engine;
    private readonly DispatcherQueue _ui;
    private readonly Random _rng = new();
    private int _loadId;
    private bool _autoplayBusy;

    public MediaPlayer Media { get; } = new();
    public List<Track> Queue { get; private set; } = new();
    public int Index { get; private set; } = -1;
    public bool Shuffle { get; private set; }
    public Repeat RepeatMode { get; private set; } = Repeat.Off;
    public bool Loading { get; private set; }
    public bool Autoplay { get; set; } = true;
    public Track? Current => Index >= 0 && Index < Queue.Count ? Queue[Index] : null;
    public bool Playing => Media.PlaybackSession.PlaybackState == MediaPlaybackState.Playing;
    public double Position => Media.PlaybackSession.Position.TotalSeconds;
    public double Duration
    {
        get
        {
            var d = Media.PlaybackSession.NaturalDuration.TotalSeconds;
            return d > 0 ? d : Current?.durationSec ?? 0;
        }
    }

    /// <summary>Something changed (song, play/pause, queue): the UI refreshes.</summary>
    public event Action? Changed;
    public event Action<string>? Message;

    public PlayerService(EngineClient engine, DispatcherQueue ui)
    {
        _engine = engine;
        _ui = ui;
        Media.AudioCategory = MediaPlayerAudioCategory.Media;
        Media.MediaEnded += (_, _) => _ui.TryEnqueue(() => Next(auto: true));
        Media.MediaFailed += (_, e) => _ui.TryEnqueue(() => { Message?.Invoke("Couldn't play this song: " + e.ErrorMessage); Next(auto: true); });
        Media.PlaybackSession.PlaybackStateChanged += (_, _) => _ui.TryEnqueue(Notify);
    }

    private void Notify() => Changed?.Invoke();

    public void Play(List<Track> tracks, int at = 0, bool shuffled = false)
    {
        if (tracks.Count == 0) return;
        Queue = tracks.ToList();
        Shuffle = shuffled;
        if (shuffled)
        {
            var first = Queue[Math.Clamp(at, 0, Queue.Count - 1)];
            Queue.RemoveAt(Math.Clamp(at, 0, Queue.Count - 1));
            Queue = Queue.OrderBy(_ => _rng.Next()).ToList();
            Queue.Insert(0, first);
            at = 0;
        }
        Index = Math.Clamp(at, 0, Queue.Count - 1);
        _ = Load();
    }

    public void PlayNext(Track t)
    {
        if (Current == null) { Play(new List<Track> { t }); return; }
        Queue.Insert(Index + 1, t);
        Notify();
    }

    public void AddToQueue(Track t)
    {
        if (Current == null) { Play(new List<Track> { t }); return; }
        Queue.Add(t);
        Notify();
    }

    public void Jump(int i)
    {
        if (i < 0 || i >= Queue.Count) return;
        Index = i;
        _ = Load();
    }

    public void Toggle()
    {
        if (Current == null) return;
        if (Playing) Media.Pause(); else Media.Play();
    }

    public void Next(bool auto = false)
    {
        if (Queue.Count == 0) return;
        if (auto && RepeatMode == Repeat.One) { Media.PlaybackSession.Position = TimeSpan.Zero; Media.Play(); return; }
        if (Index + 1 < Queue.Count) Index++;
        else if (RepeatMode == Repeat.All) Index = 0;
        else { Media.Pause(); Notify(); return; }
        _ = Load();
    }

    public void Previous()
    {
        if (Position > 4 || Index <= 0) { Media.PlaybackSession.Position = TimeSpan.Zero; return; }
        Index--;
        _ = Load();
    }

    public void Seek(double seconds) => Media.PlaybackSession.Position = TimeSpan.FromSeconds(Math.Max(0, seconds));

    public void ToggleShuffle()
    {
        Shuffle = !Shuffle;
        if (Shuffle && Index + 1 < Queue.Count)
        {
            var rest = Queue.Skip(Index + 1).OrderBy(_ => _rng.Next()).ToList();
            Queue = Queue.Take(Index + 1).Concat(rest).ToList();
        }
        Notify();
    }

    public void CycleRepeat()
    {
        RepeatMode = RepeatMode == Repeat.Off ? Repeat.All : RepeatMode == Repeat.All ? Repeat.One : Repeat.Off;
        Notify();
    }

    private async Task Load()
    {
        var t = Current;
        if (t == null) return;
        var id = ++_loadId;
        Loading = true;
        Media.Pause();
        Notify();
        try
        {
            var r = await _engine.Call("prepare", new { track = t });
            if (id != _loadId) return; // another song was picked meanwhile
            var src = r?["src"]?.ToString();
            if (string.IsNullOrEmpty(src)) { Message?.Invoke($"Couldn't find “{t.title}”, skipping it."); Next(auto: true); return; }
            var item = new MediaPlaybackItem(MediaSource.CreateFromUri(_engine.Media(src)));
            var props = item.GetDisplayProperties();
            props.Type = MediaPlaybackType.Music;
            props.MusicProperties.Title = t.title;
            props.MusicProperties.Artist = t.artist;
            if (Uri.TryCreate(t.thumbnail, UriKind.Absolute, out var art)) props.Thumbnail = RandomAccessStreamReference.CreateFromUri(art);
            item.ApplyDisplayProperties(props);
            Media.Source = item;
            Media.Play();
            _ = _engine.Call("recent", new { track = t });
            if (Index + 1 < Queue.Count) _ = _engine.Call("prepare", new { track = Queue[Index + 1], prefetch = true });
            _ = TopUpAutoplay();
        }
        catch (Exception e)
        {
            if (id == _loadId) Message?.Invoke("Couldn't play “" + t.title + "”: " + e.Message);
        }
        finally
        {
            if (id == _loadId) { Loading = false; Notify(); }
        }
    }

    /// <summary>Autoplay: when 3 or fewer songs are left, add similar ones.</summary>
    private async Task TopUpAutoplay()
    {
        if (!Autoplay || _autoplayBusy || Current == null || Queue.Count - Index - 1 > 3) return;
        _autoplayBusy = true;
        try
        {
            var r = await _engine.Call("similar", new { track = Current, exclude = Queue.TakeLast(40), max = 8 });
            var more = EngineClient.Tracks(r).Where(t => Queue.All(q => q.id != t.id)).ToList();
            if (more.Count > 0) { Queue.AddRange(more); Notify(); }
        }
        catch { /* autoplay is a bonus */ }
        finally { _autoplayBusy = false; }
    }
}
