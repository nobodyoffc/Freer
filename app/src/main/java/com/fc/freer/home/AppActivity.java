package com.fc.freer.home;

import android.content.Intent;

import com.fc.fc_ajdk.data.feipData.App;
import com.fc.freer.R;
import com.fc.freer.favorite.FavoriteKind;
import com.fc.freer.manager.FcManager;
import com.fc.freer.manager.AppManager;

import java.util.Arrays;
import java.util.List;

/** Apps on the shared Construct list ({@link ConstructActivity}). */
public class AppActivity extends ConstructActivity<App> {

    @Override protected FavoriteKind favoriteKind() { return FavoriteKind.APP; }
    @Override protected Class<App> entityClass() { return App.class; }
    @Override protected FcManager<App> manager(String fid) { return AppManager.getInstance(this, fid); }
    @Override protected int titleRes() { return R.string.apps; }
    @Override protected int aboutTitle() { return R.string.about_app_title; }
    @Override protected int aboutMessage() { return R.string.about_app_message; }
    @Override protected String nameField() { return "stdName"; }
    @Override protected boolean nameSortable() { return true; }

    @Override
    protected List<Field> fields() {
        return Arrays.asList(new Field(R.string.construct_field_name, "stdName"), new Field(R.string.construct_field_desc, "desc"), new Field(R.string.construct_field_type, "types"), new Field(R.string.construct_field_owner, "owner"), new Field(R.string.construct_field_id, "id"));
    }

    @Override protected String nameOf(App r) { return r.getStdName(); }
    @Override protected String ownerOf(App r) { return r.getOwner(); }
    @Override protected String kindLineOf(App r) { return r.getTypes() == null ? null : String.join(", ", r.getTypes()); }
    @Override protected String descOf(App r) { return r.getDesc(); }
    @Override protected Long tCddOf(App r) { return r.gettCdd(); }
    @Override protected Float tRateOf(App r) { return r.gettRate(); }
    @Override protected Long birthTimeOf(App r) { return r.getBirthTime(); }
    @Override protected Long lastTimeOf(App r) { return r.getLastTime(); }
    @Override protected Boolean activeOf(App r) { return r.isActive(); }
    @Override protected Boolean closedOf(App r) { return r.isClosed(); }
    @Override protected Boolean onChainOf(App r) { return r.getOnChain(); }

    @Override protected Class<?> createActivity() { return CreateAppActivity.class; }

    @Override
    protected void bindDownload(RowViews v, App r) {
        if (AppDownloads.sources(r).isEmpty()) return;
        v.download.setVisibility(android.view.View.VISIBLE);
        v.download.setOnClickListener(x -> AppDownloads.start(this, r));
    }

    @Override
    protected Intent updateIntent(App r) {
        return new Intent(this, UpdateAppActivity.class).putExtra(UpdateAppActivity.EXTRA_APP_JSON, json(r));
    }

    @Override
    protected Intent rateIntent(App r) {
        return new Intent(this, RateActivity.class).putExtra(RateActivity.EXTRA_APP_JSON, json(r));
    }

    @Override
    protected Intent stopIntent(String[] ids) {
        return new Intent(this, StopAppActivity.class).putExtra(StopAppActivity.EXTRA_APP_IDS, ids);
    }

    @Override
    protected Intent closeIntent(String[] ids) {
        return new Intent(this, CloseAppActivity.class).putExtra(CloseAppActivity.EXTRA_APP_IDS, ids);
    }

    @Override
    protected Intent recoverIntent(String[] ids) {
        return new Intent(this, RecoverAppActivity.class).putExtra(RecoverAppActivity.EXTRA_APP_IDS, ids);
    }

    @Override
    protected void publishDraft(App r) {
        AppPublisher.publish(this, (AppManager) manager, r, this::reload);
    }
}
