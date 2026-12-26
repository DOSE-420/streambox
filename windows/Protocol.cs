using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace StreamBoxAudio;

/// <summary>
/// Wire protocol (shared with the Android app):
///
///  Discovery  UDP broadcast, port 5003, once per second:   STREAMBOX1|name|controlPort
///  Control    TCP, port 5005, newline-delimited text:
///               phone -> PC   HELLO|udpPort|deviceName|kbps|rate   (kbps: -1 = PC default, 0 = lossless; rate: 0 = PC default)
///               PC -> phone   OK|pcName|codec|packetSamples|rate(codec: opus or pcm)  full form: OK|pcName|codec|packetSamples|sampleRate
///               both ways     PING   (every 2 s; 6 s of silence = connection dead)
///  Audio      UDP PC -> phone:   [uint32 sequence, little-endian][Opus packet]
///             opus: stereo, 10 ms frames, at 48, 24 or 16 kHz
///             pcm:  stereo 16-bit little-endian, lossless, any selectable rate, packets under the Wi-Fi MTU
/// </summary>
static class Protocol
{
    public const int DiscoveryPort = 5003;
    public const int ControlPort = 5005;

    public const int Channels = 2;
    public const int MaxOpusBytes = 1275;

    /// <summary>Selectable sample rates in Hz. Opus can carry 48/24/16 kHz; 44.1 and 96 kHz are sent as lossless PCM.</summary>
    public static readonly int[] SampleRates = { 48000, 44100, 96000, 24000, 16000 };

    public static bool OpusSupports(int rate) => rate is 48000 or 24000 or 16000 or 12000 or 8000;

    /// <summary>One capture frame is always 10 ms.</summary>
    public static int FrameSamplesFor(int rate) => rate / 100;
    public static int FrameBytesFor(int rate) => FrameSamplesFor(rate) * Channels * 2;

    /// <summary>
    /// Lossless packets split each 10 ms frame into equal parts small enough for one Wi-Fi packet
    /// (44.1 kHz: 3 x 147 samples, 48 kHz: 2 x 240, 96 kHz: 4 x 240).
    /// </summary>
    public static int PcmPacketSamples(int rate)
    {
        int frame = FrameSamplesFor(rate);
        for (int k = 1; k <= 8; k++)
            if (frame % k == 0 && (frame / k) * Channels * 2 <= 1200)
                return frame / k;
        return frame;
    }

    public const string BeaconPrefix = "STREAMBOX1";

    public static string Clean(string s) =>
        s.Replace('|', ' ').Replace('\r', ' ').Replace('\n', ' ').Trim();

    /// <summary>Subnet broadcast address of every active IPv4 interface, plus 255.255.255.255.</summary>
    public static List<IPAddress> BroadcastTargets()
    {
        var list = new List<IPAddress> { IPAddress.Broadcast };
        try
        {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up ||
                    nic.NetworkInterfaceType == NetworkInterfaceType.Loopback)
                    continue;

                foreach (var ua in nic.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork || ua.IPv4Mask == null)
                        continue;

                    var ip = ua.Address.GetAddressBytes();
                    var mask = ua.IPv4Mask.GetAddressBytes();
                    var b = new byte[4];
                    for (int i = 0; i < 4; i++) b[i] = (byte)(ip[i] | ~mask[i]);
                    list.Add(new IPAddress(b));
                }
            }
        }
        catch { /* network changed while enumerating; next beacon will retry */ }
        return list;
    }

    /// <summary>Local private IPv4 addresses, shown in the UI for manual connection.</summary>
    public static List<string> LocalAddresses()
    {
        var result = new List<string>();
        try
        {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up ||
                    nic.NetworkInterfaceType == NetworkInterfaceType.Loopback)
                    continue;

                foreach (var ua in nic.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    var b = ua.Address.GetAddressBytes();
                    bool isPrivate = b[0] == 10 ||
                                     (b[0] == 172 && b[1] >= 16 && b[1] <= 31) ||
                                     (b[0] == 192 && b[1] == 168);
                    if (isPrivate) result.Add(ua.Address.ToString());
                }
            }
        }
        catch { }
        return result;
    }
}
