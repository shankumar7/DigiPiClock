package dev.digipiclock.app;

import java.util.Locale;

/** What a file is, judged by its name: decides the icon and how it is shown. */
enum Kind {
    IMAGE, PDF, TEXT, DOCUMENT, VIDEO, AUDIO, OTHER;

    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static Kind of(String name) {
        switch (extension(name)) {
            case "jpg": case "jpeg": case "png": case "gif": case "webp": case "bmp": case "heic": case "heif":
                return IMAGE;
            case "pdf":
                return PDF;
            case "txt": case "md": case "csv": case "json": case "log": case "xml": case "html": case "py": case "java":
            case "js": case "css": case "c": case "cpp": case "h": case "sh": case "yml": case "yaml": case "ini": case "conf": case "srt":
                return TEXT;
            case "docx": case "pptx": case "odt":
                return DOCUMENT;
            case "mp4": case "m4v": case "mkv": case "webm": case "3gp": case "mov":
                return VIDEO;
            case "mp3": case "m4a": case "aac": case "wav": case "flac": case "ogg": case "opus":
                return AUDIO;
            default:
                return OTHER;
        }
    }
}
