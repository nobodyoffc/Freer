package com.fc.freer.home;

import android.content.Intent;

import com.fc.fc_ajdk.data.feipData.Code;
import com.fc.freer.R;
import com.fc.freer.favorite.FavoriteKind;
import com.fc.freer.manager.FcManager;
import com.fc.freer.manager.CodeManager;

import java.util.Arrays;
import java.util.List;

/** Codes on the shared Construct list ({@link ConstructActivity}). */
public class CodeActivity extends ConstructActivity<Code> {

    @Override protected FavoriteKind favoriteKind() { return FavoriteKind.CODE; }
    @Override protected Class<Code> entityClass() { return Code.class; }
    @Override protected FcManager<Code> manager(String fid) { return CodeManager.getInstance(this, fid); }
    @Override protected int titleRes() { return R.string.codes; }
    @Override protected int aboutTitle() { return R.string.about_code_title; }
    @Override protected int aboutMessage() { return R.string.about_code_message; }
    @Override protected String nameField() { return "name"; }
    @Override protected boolean nameSortable() { return true; }

    @Override
    protected List<Field> fields() {
        return Arrays.asList(new Field(R.string.construct_field_name, "name"), new Field(R.string.construct_field_desc, "desc"), new Field(R.string.construct_field_lang, "langs"), new Field(R.string.construct_field_owner, "owner"), new Field(R.string.construct_field_id, "id"));
    }

    @Override protected String nameOf(Code r) { return r.getName(); }
    @Override protected String ownerOf(Code r) { return r.getOwner(); }
    @Override protected String kindLineOf(Code r) { return join(r.getVer() == null ? null : "v" + r.getVer(), r.getLangs() == null ? null : String.join(", ", r.getLangs())); }
    @Override protected String descOf(Code r) { return r.getDesc(); }
    @Override protected Long tCddOf(Code r) { return r.gettCdd(); }
    @Override protected Float tRateOf(Code r) { return r.gettRate(); }
    @Override protected Long birthTimeOf(Code r) { return r.getBirthTime(); }
    @Override protected Long lastTimeOf(Code r) { return r.getLastTime(); }
    @Override protected Boolean activeOf(Code r) { return r.isActive(); }
    @Override protected Boolean closedOf(Code r) { return r.isClosed(); }
    @Override protected Boolean onChainOf(Code r) { return r.getOnChain(); }

    @Override protected Class<?> createActivity() { return CreateCodeActivity.class; }

    @Override
    protected Intent updateIntent(Code r) {
        return new Intent(this, UpdateCodeActivity.class).putExtra(UpdateCodeActivity.EXTRA_CODE_JSON, json(r));
    }

    @Override
    protected Intent rateIntent(Code r) {
        return new Intent(this, RateActivity.class).putExtra(RateActivity.EXTRA_CODE_JSON, json(r));
    }

    @Override
    protected Intent stopIntent(String[] ids) {
        return new Intent(this, StopCodeActivity.class).putExtra(StopCodeActivity.EXTRA_CODE_IDS, ids);
    }

    @Override
    protected Intent closeIntent(String[] ids) {
        return new Intent(this, CloseCodeActivity.class).putExtra(CloseCodeActivity.EXTRA_CODE_IDS, ids);
    }

    @Override
    protected Intent recoverIntent(String[] ids) {
        return new Intent(this, RecoverCodeActivity.class).putExtra(RecoverCodeActivity.EXTRA_CODE_IDS, ids);
    }
}
