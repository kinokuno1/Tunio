using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Tunio;

/// <summary>A song, with the same fields as on every other Tunio app.</summary>
public sealed class Track
{
    public string id { get; set; } = "";
    public string source { get; set; } = "OTHER";
    public string title { get; set; } = "";
    public string artist { get; set; } = "";
    public int durationSec { get; set; }
    public string? thumbnail { get; set; }
    public string? url { get; set; }
    public string? matchedUrl { get; set; }

    public string Duration => durationSec <= 0 ? "" : Fmt.Time(durationSec);
}

public sealed class Playlist
{
    public string id { get; set; } = "";
    public string name { get; set; } = "";
    public List<string> trackIds { get; set; } = new();
    public string? cover { get; set; }
    public string? sourceUrl { get; set; }
}

public sealed class LibraryData
{
    public Dictionary<string, Track> tracks { get; set; } = new();
    public List<string> liked { get; set; } = new();
    public List<Playlist> playlists { get; set; } = new();
    public List<string> recent { get; set; } = new();

    public List<Track> Get(IEnumerable<string> ids) => ids.Where(tracks.ContainsKey).Select(i => tracks[i]).ToList();
    public string? Cover(Playlist p) => p.cover ?? p.trackIds.Select(i => tracks.GetValueOrDefault(i)?.thumbnail).FirstOrDefault(t => t != null);
}

public static class Fmt
{
    public static string Time(double s)
    {
        if (double.IsNaN(s) || s < 0) s = 0;
        var t = (int)s;
        return t >= 3600 ? $"{t / 3600}:{t / 60 % 60:00}:{t % 60:00}" : $"{t / 60}:{t % 60:00}";
    }
}

/// <summary>
/// Starts TunioEngine.exe (hidden) and talks to its local API. The engine stops by itself when Tunio closes
/// (its input is closed), so it never keeps running in the background.
/// </summary>
public sealed class EngineClient
{
    private Process? _proc;
    private HttpClient? _http;
    public string Base { get; private set; } = "";
    public string Token { get; private set; } = "";
    public static readonly JsonSerializerOptions Json = new() { PropertyNameCaseInsensitive = true };

    public async Task StartAsync()
    {
        var exe = Path.Combine(AppContext.BaseDirectory, "engine", "TunioEngine.exe");
        if (!File.Exists(exe)) throw new FileNotFoundException("Tunio's engine is missing (engine\\TunioEngine.exe). Unzip the whole folder.");
        var psi = new ProcessStartInfo(exe)
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            WorkingDirectory = Path.GetDirectoryName(exe)!,
        };
        _proc = Process.Start(psi) ?? throw new InvalidOperationException("Couldn't start Tunio's engine");
        var ready = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        _proc.OutputDataReceived += (_, e) => { if (e.Data?.StartsWith("TUNIO_READY") == true) ready.TrySetResult(e.Data); };
        _proc.ErrorDataReceived += (_, _) => { };
        _proc.EnableRaisingEvents = true;
        _proc.Exited += (_, _) => ready.TrySetException(new InvalidOperationException("Tunio's engine stopped while starting"));
        _proc.BeginOutputReadLine();
        _proc.BeginErrorReadLine();
        var line = await ready.Task.WaitAsync(TimeSpan.FromSeconds(90));
        var parts = line.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        Base = parts[1];
        Token = parts[2];
        _http = new HttpClient { BaseAddress = new Uri(Base), Timeout = TimeSpan.FromMinutes(5) };
        _http.DefaultRequestHeaders.Add("X-Tunio-Token", Token);
    }

    public async Task<JsonNode?> Call(string path, object? body = null)
    {
        if (_http == null) throw new InvalidOperationException("Tunio's engine isn't running");
        using var content = new StringContent(JsonSerializer.Serialize(body ?? new { }), Encoding.UTF8, "application/json");
        using var r = await _http.PostAsync("/api/" + path, content);
        var text = await r.Content.ReadAsStringAsync();
        var node = string.IsNullOrWhiteSpace(text) ? null : JsonNode.Parse(text);
        if (!r.IsSuccessStatusCode) throw new InvalidOperationException(node?["error"]?.ToString() ?? $"Error {(int)r.StatusCode}");
        return node;
    }

    public async Task<T?> Call<T>(string path, object? body = null)
    {
        var n = await Call(path, body);
        return n == null ? default : n.Deserialize<T>(Json);
    }

    public static List<Track> Tracks(JsonNode? n) => n?["tracks"]?.Deserialize<List<Track>>(Json) ?? new();

    /// <summary>The audio address the player opens (the engine checks the token).</summary>
    public Uri Media(string src) => new(Base + src + (src.Contains('?') ? "&" : "?") + "t=" + Uri.EscapeDataString(Token));

    public void Stop()
    {
        try { _proc?.StandardInput.Close(); } catch { }
        try { if (_proc is { HasExited: false }) _proc.WaitForExit(1500); } catch { }
        try { if (_proc is { HasExited: false }) _proc.Kill(); } catch { }
    }
}
