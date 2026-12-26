using System.Diagnostics;
using System.Runtime.InteropServices;

namespace StreamBoxAudio;

static class Program
{
    [StructLayout(LayoutKind.Sequential)]
    struct PROCESS_POWER_THROTTLING_STATE
    {
        public uint Version;
        public uint ControlMask;
        public uint StateMask;
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool SetProcessInformation(IntPtr process, int informationClass,
        ref PROCESS_POWER_THROTTLING_STATE info, uint size);

    /// <summary>Keep Windows from slowing this app down while it sits in the tray or the PC is busy.</summary>
    static void PrioritizeProcess()
    {
        try { Process.GetCurrentProcess().PriorityClass = ProcessPriorityClass.AboveNormal; } catch { }
        try
        {
            // Opt out of EcoQoS / power throttling (ProcessPowerThrottling = 4).
            var state = new PROCESS_POWER_THROTTLING_STATE { Version = 1, ControlMask = 1, StateMask = 0 };
            SetProcessInformation(Process.GetCurrentProcess().Handle, 4, ref state,
                (uint)Marshal.SizeOf<PROCESS_POWER_THROTTLING_STATE>());
        }
        catch { }
    }

    [STAThread]
    static void Main(string[] args)
    {
        using var mutex = new Mutex(true, @"Local\StreamBoxAudio.SingleInstance", out bool isFirst);
        if (!isFirst)
        {
            MessageBox.Show("StreamBox Audio is already running. Look for it in the system tray.",
                "StreamBox Audio", MessageBoxButtons.OK, MessageBoxIcon.Information);
            return;
        }

        PrioritizeProcess();
        ApplicationConfiguration.Initialize();

        var server = new StreamServer();
        try
        {
            server.Start();
        }
        catch (Exception ex)
        {
            MessageBox.Show(
                $"StreamBox Audio could not start: {ex.Message}\n\nIs another program using TCP port {Protocol.ControlPort}?",
                "StreamBox Audio", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return;
        }

        Application.Run(new MainForm(server, startHidden: args.Contains("--minimized")));
        server.Dispose();
    }
}
