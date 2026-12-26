using Microsoft.UI.Xaml;

namespace Tunio;

public partial class App : Application
{
    public static MainWindow? Window { get; private set; }

    /// <summary>%LOCALAPPDATA%\Tunio\crash.log: what went wrong, if Tunio ever closes by itself.</summary>
    public static string CrashLog => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Tunio", "crash.log");

    public App()
    {
        UnhandledException += (_, e) => Log(e.Exception);
        AppDomain.CurrentDomain.UnhandledException += (_, e) => Log(e.ExceptionObject as Exception);
        if (Environment.GetEnvironmentVariable("TUNIO_DEBUG") == "1") // automated tests: every error, even handled ones
            AppDomain.CurrentDomain.FirstChanceException += (_, e) => Log(e.Exception);
        InitializeComponent();
    }

    public static void Log(Exception? e)
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(CrashLog)!);
            File.AppendAllText(CrashLog, $"{DateTime.Now:u} {e}\n\n");
        }
        catch { }
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        try
        {
            Window = new MainWindow();
            Window.Activate();
        }
        catch (Exception e)
        {
            Log(e);
            throw;
        }
    }
}
