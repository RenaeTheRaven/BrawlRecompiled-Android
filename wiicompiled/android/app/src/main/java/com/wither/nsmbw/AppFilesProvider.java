package com.wither.nsmbw;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Locale;

/**
 * The app's folder (Android/data/<package>/files, which file managers can't open since Android 11) as
 * "Brawl Recompiled" in the system's Files app and file pickers: SD for mods, saves, settings and logs.
 * Document ids are "root:" and the path below the folder.
 */
public final class AppFilesProvider extends DocumentsProvider {
    static final String AUTHORITY_SUFFIX = ".files";
    static final String ROOT = "root";

    private static final String[] ROOT_COLUMNS = {
        Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
        Root.COLUMN_DOCUMENT_ID, Root.COLUMN_AVAILABLE_BYTES,
    };
    private static final String[] DOCUMENT_COLUMNS = {
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS, Document.COLUMN_SIZE,
    };

    private File base() { return AppFiles.baseDir(getContext()); }

    static String rootDocumentId() { return ROOT + ":"; }

    private String idOf(File file) throws FileNotFoundException {
        try {
            final String basePath = base().getCanonicalPath();
            final String path = file.getCanonicalPath();
            if (path.equals(basePath)) return rootDocumentId();
            if (!path.startsWith(basePath + File.separator)) throw new FileNotFoundException(path);
            return ROOT + ":" + path.substring(basePath.length() + 1);
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    private File fileOf(String documentId) throws FileNotFoundException {
        if (documentId == null || !documentId.startsWith(ROOT + ":")) throw new FileNotFoundException(documentId);
        final File file = new File(base(), documentId.substring(ROOT.length() + 1));
        try {
            final String basePath = base().getCanonicalPath();
            final String path = file.getCanonicalPath();
            if (!path.equals(basePath) && !path.startsWith(basePath + File.separator)) {
                throw new FileNotFoundException(documentId);
            }
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        return file;
    }

    @Override
    public boolean onCreate() { return true; }

    @Override
    public Cursor queryRoots(String[] projection) {
        AppFiles.modsDir(getContext());
        final MatrixCursor result = new MatrixCursor(projection != null ? projection : ROOT_COLUMNS);
        result.newRow()
                .add(Root.COLUMN_ROOT_ID, ROOT)
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD | Root.FLAG_LOCAL_ONLY)
                .add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
                .add(Root.COLUMN_TITLE, getContext().getApplicationInfo().loadLabel(getContext().getPackageManager()))
                .add(Root.COLUMN_SUMMARY, "Mods (SD), saves, settings and crash logs")
                .add(Root.COLUMN_DOCUMENT_ID, rootDocumentId())
                .add(Root.COLUMN_AVAILABLE_BYTES, base().getFreeSpace());
        return result;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        final MatrixCursor result = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        addRow(result, fileOf(documentId));
        return result;
    }

    @Override
    public Cursor queryChildDocuments(String parentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        final MatrixCursor result = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        final File[] children = fileOf(parentId).listFiles();
        if (children != null) for (File child : children) addRow(result, child);
        return result;
    }

    private void addRow(MatrixCursor result, File file) throws FileNotFoundException {
        if (!file.exists()) throw new FileNotFoundException(file.getPath());
        final boolean isRoot = idOf(file).equals(rootDocumentId());
        int flags = 0;
        if (file.isDirectory()) {
            flags |= Document.FLAG_DIR_SUPPORTS_CREATE;
        } else {
            flags |= Document.FLAG_SUPPORTS_WRITE;
        }
        if (!isRoot) flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_MOVE;
        result.newRow()
                .add(Document.COLUMN_DOCUMENT_ID, idOf(file))
                .add(Document.COLUMN_DISPLAY_NAME, isRoot ? getContext().getApplicationInfo().loadLabel(getContext().getPackageManager()) : file.getName())
                .add(Document.COLUMN_MIME_TYPE, mimeOf(file))
                .add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
                .add(Document.COLUMN_FLAGS, flags)
                .add(Document.COLUMN_SIZE, file.isDirectory() ? null : file.length());
    }

    private static String mimeOf(File file) {
        if (file.isDirectory()) return Document.MIME_TYPE_DIR;
        final String name = file.getName();
        final int dot = name.lastIndexOf('.');
        if (dot >= 0) {
            final String mime = MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
            if (mime != null) return mime;
        }
        return "application/octet-stream";
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        return ParcelFileDescriptor.open(fileOf(documentId), ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public boolean isChildDocument(String parentId, String documentId) {
        try {
            final String parent = fileOf(parentId).getCanonicalPath();
            final String child = fileOf(documentId).getCanonicalPath();
            return child.startsWith(parent + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public String createDocument(String parentId, String mimeType, String displayName) throws FileNotFoundException {
        final File parent = fileOf(parentId);
        final String clean = displayName.replace('/', '_');
        File file = new File(parent, clean);
        // A name that is taken gets " (1)", " (2)"... before its extension, as Android's own storage does.
        final int dot = Document.MIME_TYPE_DIR.equals(mimeType) ? -1 : clean.lastIndexOf('.');
        final String stem = dot > 0 ? clean.substring(0, dot) : clean;
        final String ext = dot > 0 ? clean.substring(dot) : "";
        for (int i = 1; file.exists(); ++i) file = new File(parent, stem + " (" + i + ")" + ext);
        try {
            final boolean made = Document.MIME_TYPE_DIR.equals(mimeType) ? file.mkdir() : file.createNewFile();
            if (!made) throw new FileNotFoundException("cannot create " + file.getName());
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        return idOf(file);
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        final File file = fileOf(documentId);
        if (idOf(file).equals(rootDocumentId())) throw new FileNotFoundException("the app's folder stays");
        AppFiles.deleteRecursively(file);
        if (file.exists()) throw new FileNotFoundException("cannot delete " + file.getName());
    }

    @Override
    public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        final File file = fileOf(documentId);
        final File target = new File(file.getParentFile(), displayName.replace('/', '_'));
        if (target.exists() || !file.renameTo(target)) throw new FileNotFoundException("cannot rename " + file.getName());
        return idOf(target);
    }

    @Override
    public String moveDocument(String documentId, String sourceParentId, String targetParentId)
            throws FileNotFoundException {
        final File file = fileOf(documentId);
        final File target = new File(fileOf(targetParentId), file.getName());
        if (target.exists() || !file.renameTo(target)) throw new FileNotFoundException("cannot move " + file.getName());
        return idOf(target);
    }

    @Override
    public void removeDocument(String documentId, String parentId) throws FileNotFoundException {
        deleteDocument(documentId);
    }
}
