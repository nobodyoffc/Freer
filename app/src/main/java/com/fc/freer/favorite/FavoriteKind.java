package com.fc.freer.favorite;

import com.fc.fc_ajdk.constants.IndicesNames;
import com.fc.fc_ajdk.data.fcData.FcEntity;
import com.fc.fc_ajdk.data.feipData.App;
import com.fc.fc_ajdk.data.feipData.Code;
import com.fc.fc_ajdk.data.feipData.Protocol;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.data.feipData.Work;
import com.fc.freer.R;
import com.fc.freer.work.WorkKind;

/**
 * What a favorite can be: a published work or a Construct record. The wire names are the ones in
 * FAVORITES_SPEC.md, shared with Freer Mac and iOS.
 */
public enum FavoriteKind {
    TEXT("text", IndicesNames.TEXT, Work.class, R.drawable.ic_article, R.string.texts_title),
    IMAGE("image", IndicesNames.IMAGE, Work.class, R.drawable.ic_photo, R.string.images_title),
    SOUND("sound", IndicesNames.SOUND, Work.class, R.drawable.ic_sound, R.string.sounds_title),
    VIDEO("video", IndicesNames.VIDEO, Work.class, R.drawable.ic_movie, R.string.videos_title),
    APP("app", IndicesNames.APP, App.class, R.drawable.ic_app, R.string.favorites_title_app),
    SERVICE("service", IndicesNames.SERVICE, Service.class, R.drawable.ic_service, R.string.favorites_title_service),
    PROTOCOL("protocol", IndicesNames.PROTOCOL, Protocol.class, R.drawable.ic_protocol, R.string.favorites_title_protocol),
    CODE("code", IndicesNames.CODE, Code.class, R.drawable.ic_code, R.string.favorites_title_code);

    public static final String EXTRA = "favorite_kind";

    /** The kind's name in the spec and in a future sync document. */
    public final String wire;
    /** The chain index its records are read from. */
    public final String index;
    public final Class<? extends FcEntity> entityClass;
    public final int icon;
    /** For a work kind, the pane's title; for a Construct kind, its Favorites screen's title. */
    public final int title;

    FavoriteKind(String wire, String index, Class<? extends FcEntity> entityClass, int icon, int title) {
        this.wire = wire;
        this.index = index;
        this.entityClass = entityClass;
        this.icon = icon;
        this.title = title;
    }

    public boolean isWork() {
        return entityClass == Work.class;
    }

    public static FavoriteKind of(WorkKind kind) {
        switch (kind) {
            case IMAGE: return IMAGE;
            case SOUND: return SOUND;
            case VIDEO: return VIDEO;
            case TEXT:
            default: return TEXT;
        }
    }

    public static FavoriteKind from(String name) {
        if (name != null) {
            for (FavoriteKind k : values()) {
                if (k.name().equals(name) || k.wire.equals(name)) return k;
            }
        }
        return APP;
    }
}
