using System.Windows;
using LibVLCSharp.Shared;

namespace DreamTV;

public partial class App : Application
{
    /** محرك VLC (واحد للتطبيق كله) */
    public static LibVLC Vlc { get; private set; }

    protected override void OnStartup(StartupEventArgs e)
    {
        DreamTV.Core.Theme.Apply(Resources);
        LibVLCSharp.Shared.Core.Initialize();
        Vlc = new LibVLC("--network-caching=3000", "--live-caching=3000", "--http-reconnect", "--no-video-title-show");
        DispatcherUnhandledException += (_, ev) => { ev.Handled = true; };
        base.OnStartup(e);
    }

    protected override void OnExit(ExitEventArgs e)
    {
        DreamTV.Core.Settings.Save();
        base.OnExit(e);
    }
}
