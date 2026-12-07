package net.pyrocube.core.internal.pump.region;

/**
 * What a backup copied.
 *
 * @param files number of files written to the target
 * @param bytes their total size
 */
public record BackupReport(int files, long bytes) {
    public BackupReport plus(BackupReport other) {
        return new BackupReport(files + other.files, bytes + other.bytes);
    }
}
