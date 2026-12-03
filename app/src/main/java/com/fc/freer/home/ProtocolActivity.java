package com.fc.freer.home;

import android.content.Intent;

import com.fc.fc_ajdk.data.feipData.Protocol;
import com.fc.freer.R;
import com.fc.freer.favorite.FavoriteKind;
import com.fc.freer.manager.FcManager;
import com.fc.freer.manager.ProtocolManager;

import java.util.Arrays;
import java.util.List;

/** Protocols on the shared Construct list ({@link ConstructActivity}). */
public class ProtocolActivity extends ConstructActivity<Protocol> {

    @Override protected FavoriteKind favoriteKind() { return FavoriteKind.PROTOCOL; }
    @Override protected Class<Protocol> entityClass() { return Protocol.class; }
    @Override protected FcManager<Protocol> manager(String fid) { return ProtocolManager.getInstance(this, fid); }
    @Override protected int titleRes() { return R.string.protocols; }
    @Override protected int aboutTitle() { return R.string.about_protocol_title; }
    @Override protected int aboutMessage() { return R.string.about_protocol_message; }
    @Override protected String nameField() { return "name"; }
    @Override protected boolean nameSortable() { return true; }

    @Override
    protected List<Field> fields() {
        return Arrays.asList(new Field(R.string.construct_field_name, "name"), new Field(R.string.construct_field_desc, "desc"), new Field(R.string.construct_field_type, "type"), new Field(R.string.construct_field_lang, "lang"), new Field(R.string.construct_field_owner, "owner"), new Field(R.string.construct_field_id, "id"));
    }

    @Override protected String nameOf(Protocol r) { return r.getName(); }
    @Override protected String ownerOf(Protocol r) { return r.getOwner(); }
    @Override protected String kindLineOf(Protocol r) { return join(r.getType(), r.getSn() == null ? null : "FEIP" + r.getSn(), r.getVer() == null ? null : "v" + r.getVer(), r.getLang()); }
    @Override protected String descOf(Protocol r) { return r.getDesc(); }
    @Override protected Long tCddOf(Protocol r) { return r.gettCdd(); }
    @Override protected Float tRateOf(Protocol r) { return r.gettRate(); }
    @Override protected Long birthTimeOf(Protocol r) { return r.getBirthTime(); }
    @Override protected Long lastTimeOf(Protocol r) { return r.getLastTime(); }
    @Override protected Boolean activeOf(Protocol r) { return r.isActive(); }
    @Override protected Boolean closedOf(Protocol r) { return r.isClosed(); }
    @Override protected Boolean onChainOf(Protocol r) { return r.getOnChain(); }

    @Override protected Class<?> createActivity() { return CreateProtocolActivity.class; }

    @Override
    protected Intent updateIntent(Protocol r) {
        return new Intent(this, UpdateProtocolActivity.class).putExtra(UpdateProtocolActivity.EXTRA_PROTOCOL_JSON, json(r));
    }

    @Override
    protected Intent rateIntent(Protocol r) {
        return new Intent(this, RateActivity.class).putExtra(RateActivity.EXTRA_PROTOCOL_JSON, json(r));
    }

    @Override
    protected Intent stopIntent(String[] ids) {
        return new Intent(this, StopProtocolActivity.class).putExtra(StopProtocolActivity.EXTRA_PROTOCOL_IDS, ids);
    }

    @Override
    protected Intent closeIntent(String[] ids) {
        return new Intent(this, CloseProtocolActivity.class).putExtra(CloseProtocolActivity.EXTRA_PROTOCOL_IDS, ids);
    }

    @Override
    protected Intent recoverIntent(String[] ids) {
        return new Intent(this, RecoverProtocolActivity.class).putExtra(RecoverProtocolActivity.EXTRA_PROTOCOL_IDS, ids);
    }
}
