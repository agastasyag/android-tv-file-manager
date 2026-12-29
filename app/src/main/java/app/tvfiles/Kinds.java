package app.tvfiles;

import android.webkit.MimeTypeMap;

import java.util.Locale;

/** File type by extension: icon, tint and MIME type. */
final class Kinds {
    static final int FOLDER = 0, IMAGE = 1, VIDEO = 2, AUDIO = 3, APK = 4, ARCHIVE = 5, TEXT = 6, OTHER = 7;

    private Kinds() {}

    static String ext(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static int of(String name) {
        switch (ext(name)) {
            case "jpg": case "jpeg": case "png": case "gif": case "webp": case "bmp": case "heic": case "heif": case "avif":
                return IMAGE;
            case "mp4": case "mkv": case "avi": case "mov": case "webm": case "m4v": case "ts": case "m2ts": case "mpg":
            case "mpeg": case "wmv": case "flv": case "3gp": case "vob":
                return VIDEO;
            case "mp3": case "flac": case "m4a": case "aac": case "ogg": case "opus": case "wav": case "wma": case "mka":
                return AUDIO;
            case "apk":
                return APK;
            case "zip": case "rar": case "7z": case "tar": case "gz": case "tgz": case "bz2": case "xz": case "apks": case "xapk":
                return ARCHIVE;
            case "txt": case "md": case "log": case "json": case "xml": case "csv": case "srt": case "ass": case "vtt":
            case "nfo": case "ini": case "conf": case "pdf": case "html": case "htm":
                return TEXT;
            default:
                return OTHER;
        }
    }

    static int icon(int kind) {
        switch (kind) {
            case FOLDER: return R.drawable.ic_folder;
            case IMAGE: return R.drawable.ic_image;
            case VIDEO: return R.drawable.ic_video;
            case AUDIO: return R.drawable.ic_audio;
            case APK: return R.drawable.ic_apk;
            case ARCHIVE: return R.drawable.ic_archive;
            case TEXT: return R.drawable.ic_doc;
            default: return R.drawable.ic_file;
        }
    }

    static int tint(int kind) {
        switch (kind) {
            case FOLDER: return R.color.ic_folder;
            case IMAGE: return R.color.ic_image;
            case VIDEO: return R.color.ic_video;
            case AUDIO: return R.color.ic_audio;
            case APK: return R.color.ic_apk;
            case ARCHIVE: return R.color.ic_archive;
            default: return R.color.ic_doc;
        }
    }

    static String mime(String name) {
        String e = ext(name);
        if (e.equals("apk")) return "application/vnd.android.package-archive";
        if (e.equals("mkv")) return "video/x-matroska";
        if (e.equals("srt")) return "application/x-subrip";
        String m = e.isEmpty() ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
        if (m != null) return m;
        switch (of(name)) {
            case IMAGE: return "image/*";
            case VIDEO: return "video/*";
            case AUDIO: return "audio/*";
            case TEXT: return "text/plain";
            default: return "application/octet-stream";
        }
    }

    /** Case-insensitive, with digit runs compared as numbers: "Episode 2" before "Episode 10". */
    static int natural(String a, String b) {
        int i = 0, j = 0, na = a.length(), nb = b.length();
        while (i < na && j < nb) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int si = i, sj = j;
                while (i < na && Character.isDigit(a.charAt(i))) i++;
                while (j < nb && Character.isDigit(b.charAt(j))) j++;
                String da = a.substring(si, i).replaceFirst("^0+(?=.)", ""), db = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                if (da.length() != db.length()) return da.length() - db.length();
                int c = da.compareTo(db);
                if (c != 0) return c;
            } else {
                int c = Character.compare(Character.toLowerCase(ca), Character.toLowerCase(cb));
                if (c != 0) return c;
                i++; j++;
            }
        }
        return (na - i) - (nb - j);
    }
}
