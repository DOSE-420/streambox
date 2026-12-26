using System.Text.Json;

namespace StreamBoxAudio;

sealed class AppSettings
{
    /// <summary>Opus bitrate in kbps; 0 = lossless PCM.</summary>
    public int BitrateKbps { get; set; } = 256;
    /// <summary>Sample rate in Hz used when the phone does not ask for a specific one.</summary>
    public int SampleRate { get; set; } = 48000;
    public string DisplayName { get; set; } = "";

    public string EffectiveName =>
        string.IsNullOrWhiteSpace(DisplayName) ? Environment.MachineName : DisplayName.Trim();

    static readonly string FilePath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
        "StreamBoxAudio", "settings.json");

    public static AppSettings Current { get; } = Load();

    static AppSettings Load()
    {
        try
        {
            if (File.Exists(FilePath))
                return JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(FilePath)) ?? new AppSettings();
        }
        catch { }
        return new AppSettings();
    }

    public void Save()
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
            File.WriteAllText(FilePath, JsonSerializer.Serialize(this));
        }
        catch { }
    }
}
