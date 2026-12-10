package com.fc.freer.work;

import com.fc.fc_ajdk.constants.IndicesNames;
import com.fc.freer.R;

/**
 * Which protocol a published work belongs to: FEIP21 Text, FEIP24 Image, FEIP23 Sound or FEIP25 Video, as on
 * Freer Mac and iOS (their {@code MediaKind} plus Text).
 *
 * <p>The three share one record shape, one set of ops (publish, update, delete, recover, rate)
 * and one lifecycle. What differs is the protocol, the index, and how the op names its
 * subject: {@code textId}/{@code imageId}/{@code soundId}/{@code videoId}. A carve that names a {@code imageId}
 * on the video protocol is accepted here and dropped by the parser, so the key lives only here.
 * Text alone has {@code type}; an Image has no {@code cover}, because it is what covers are.
 */
public enum WorkKind {
    TEXT(IndicesNames.TEXT, "Text", new String[]{"text/*", "application/pdf", "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/rtf", "application/vnd.oasis.opendocument.text"},
            20L << 20,
            R.drawable.ic_article, R.string.menu_text, R.string.texts_title,
            R.string.publish_text, R.string.update_text,
            R.string.texts_empty_mine, R.string.texts_empty_discover, R.string.texts_empty_deleted,
            R.string.text_pick_file, R.string.text_file_note, R.string.text_keep_file, R.string.text_no_file,
            R.string.text_uploading, R.string.text_too_large, R.string.text_read_failed,
            R.string.text_published, R.string.text_updated, R.string.text_deleted_done, R.string.text_recovered_done,
            R.string.text_delete_confirm, R.string.text_fetching, R.string.text_field_id),
    IMAGE(IndicesNames.IMAGE, "Image", new String[]{"image/*"},
            20L << 20,
            R.drawable.ic_photo, R.string.menu_image, R.string.images_title,
            R.string.publish_image, R.string.update_image,
            R.string.images_empty_mine, R.string.images_empty_discover, R.string.images_empty_deleted,
            R.string.image_pick_file, R.string.image_file_note, R.string.image_keep_file, R.string.image_no_file,
            R.string.image_uploading, R.string.image_too_large, R.string.image_read_failed,
            R.string.image_published, R.string.image_updated, R.string.image_deleted_done, R.string.image_recovered_done,
            R.string.image_delete_confirm, R.string.image_fetching, R.string.image_field_id),
    SOUND(IndicesNames.SOUND, "Sound", new String[]{"audio/*"},
            200L << 20,
            R.drawable.ic_sound, R.string.menu_sound, R.string.sounds_title,
            R.string.publish_sound, R.string.update_sound,
            R.string.sounds_empty_mine, R.string.sounds_empty_discover, R.string.sounds_empty_deleted,
            R.string.sound_pick_file, R.string.sound_file_note, R.string.sound_keep_file, R.string.sound_no_file,
            R.string.sound_uploading, R.string.sound_too_large, R.string.sound_read_failed,
            R.string.sound_published, R.string.sound_updated, R.string.sound_deleted_done, R.string.sound_recovered_done,
            R.string.sound_delete_confirm, R.string.sound_fetching, R.string.sound_field_id),
    VIDEO(IndicesNames.VIDEO, "Video", new String[]{"video/*"},
            1L << 30,
            R.drawable.ic_movie, R.string.menu_video, R.string.videos_title,
            R.string.publish_video, R.string.update_video,
            R.string.videos_empty_mine, R.string.videos_empty_discover, R.string.videos_empty_deleted,
            R.string.video_pick_file, R.string.video_file_note, R.string.video_keep_file, R.string.video_no_file,
            R.string.video_uploading, R.string.video_too_large, R.string.video_read_failed,
            R.string.video_published, R.string.video_updated, R.string.video_deleted_done, R.string.video_recovered_done,
            R.string.video_delete_confirm, R.string.video_fetching, R.string.video_field_id);

    public static final String EXTRA = "work_kind";

    /** The index {@code base.search} reads, which is also the lower-case protocol name. */
    public final String index;
    /** The protocol name as the wire spells it, for {@code Feip.fromName}. */
    public final String protocolName;
    /** What the file picker offers. */
    public final String[] mimeTypes;
    /** Larger files are refused on upload and on fetch. */
    public final long maxBytes;

    public final int icon;
    public final int menuLabel;
    public final int listTitle;
    public final int publishTitle;
    public final int updateTitle;
    public final int emptyMine;
    public final int emptyDiscover;
    public final int emptyDeleted;
    public final int pickFile;
    public final int fileNote;
    public final int keepFile;
    public final int noFile;
    public final int uploading;
    public final int tooLarge;
    public final int readFailed;
    public final int published;
    public final int updated;
    public final int deletedDone;
    public final int recoveredDone;
    public final int deleteConfirm;
    public final int fetching;
    public final int fieldId;

    WorkKind(String index, String protocolName, String[] mimeTypes, long maxBytes,
             int icon, int menuLabel, int listTitle, int publishTitle, int updateTitle,
             int emptyMine, int emptyDiscover, int emptyDeleted,
             int pickFile, int fileNote, int keepFile, int noFile,
             int uploading, int tooLarge, int readFailed,
             int published, int updated, int deletedDone, int recoveredDone,
             int deleteConfirm, int fetching, int fieldId) {
        this.index = index;
        this.protocolName = protocolName;
        this.mimeTypes = mimeTypes;
        this.maxBytes = maxBytes;
        this.icon = icon;
        this.menuLabel = menuLabel;
        this.listTitle = listTitle;
        this.publishTitle = publishTitle;
        this.updateTitle = updateTitle;
        this.emptyMine = emptyMine;
        this.emptyDiscover = emptyDiscover;
        this.emptyDeleted = emptyDeleted;
        this.pickFile = pickFile;
        this.fileNote = fileNote;
        this.keepFile = keepFile;
        this.noFile = noFile;
        this.uploading = uploading;
        this.tooLarge = tooLarge;
        this.readFailed = readFailed;
        this.published = published;
        this.updated = updated;
        this.deletedDone = deletedDone;
        this.recoveredDone = recoveredDone;
        this.deleteConfirm = deleteConfirm;
        this.fetching = fetching;
        this.fieldId = fieldId;
    }

    /** {@code textId}, {@code imageId}, {@code videoId}: the op field naming one record. */
    public String subjectKey() {
        return index + "Id";
    }

    /** {@code textIds}, {@code imageIds}, {@code videoIds}: delete and recover take a list. */
    public String subjectsKey() {
        return index + "Ids";
    }

    /** Text, Sound and Video name a cover; an Image is the cover. */
    public boolean hasCover() {
        return this != IMAGE;
    }

    /** Sound and Video play rather than show. */
    public boolean plays() {
        return this == SOUND || this == VIDEO;
    }

    /** Only Text has {@code type}. */
    public boolean hasType() {
        return this == TEXT;
    }

    public static WorkKind from(String name) {
        if (name != null) {
            for (WorkKind kind : values()) {
                if (kind.name().equals(name)) return kind;
            }
        }
        return IMAGE;
    }
}
