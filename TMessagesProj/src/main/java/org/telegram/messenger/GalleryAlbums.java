package org.telegram.messenger;

import java.util.ArrayList;
import java.util.IdentityHashMap;

/** Per-screen album descriptors. Rows are fetched only when a visible cell asks for them. */
public final class GalleryAlbums {
    public final ArrayList<MediaController.AlbumEntry> mediaAlbums = new ArrayList<>();
    public MediaController.AlbumEntry allMedia;
    private final IdentityHashMap<MediaController.AlbumEntry, PagedGalleryIndex.Album> albums = new IdentityHashMap<>();
    private PagedGalleryIndex index;

    public void update(PagedGalleryIndex current, boolean photosOnly) {
        index = current;
        mediaAlbums.clear();
        albums.clear();
        allMedia = null;
        if (index == null || index.isClosed()) return;
        for (PagedGalleryIndex.Album source : photosOnly ? index.getPhotoAlbums() : index.getAlbums()) {
            MediaController.AlbumEntry entry = new MediaController.AlbumEntry(source.bucketId, source.name, source.coverPhoto);
            entry.videoOnly = source.videoOnly;
            if (source == (photosOnly ? index.getAllPhotos() : index.getAllMedia())) allMedia = entry;
            mediaAlbums.add(entry);
            albums.put(entry, source);
        }
    }

    public PagedGalleryIndex.Album album(MediaController.AlbumEntry entry) {
        return albums.get(entry);
    }

    public MediaController.AlbumEntry findMedia(MediaController.AlbumEntry previous) {
        if (previous == null) return null;
        for (MediaController.AlbumEntry entry : mediaAlbums) {
            if (entry.bucketId == previous.bucketId && entry.videoOnly == previous.videoOnly
                    && (entry.bucketId != 0 || java.util.Objects.equals(entry.bucketName, previous.bucketName))) {
                return entry;
            }
        }
        return null;
    }

    public PagedGalleryIndex index() {
        return index;
    }
}
