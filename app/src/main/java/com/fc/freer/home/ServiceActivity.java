package com.fc.freer.home;

import android.content.Intent;

import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.freer.R;
import com.fc.freer.favorite.FavoriteKind;
import com.fc.freer.manager.FcManager;
import com.fc.freer.manager.ServiceManager;

import java.util.Arrays;
import java.util.List;

/** Services on the shared Construct list ({@link ConstructActivity}). */
public class ServiceActivity extends ConstructActivity<Service> {

    @Override protected FavoriteKind favoriteKind() { return FavoriteKind.SERVICE; }
    @Override protected Class<Service> entityClass() { return Service.class; }
    @Override protected FcManager<Service> manager(String fid) { return ServiceManager.getInstance(this, fid); }
    @Override protected int titleRes() { return R.string.services; }
    @Override protected int aboutTitle() { return R.string.about_service_title; }
    @Override protected int aboutMessage() { return R.string.about_service_message; }
    @Override protected String nameField() { return "stdName"; }
    @Override protected boolean nameSortable() { return false; }

    @Override
    protected List<Field> fields() {
        return Arrays.asList(new Field(R.string.construct_field_name, "stdName"), new Field(R.string.construct_field_desc, "desc"), new Field(R.string.construct_field_type, "type"), new Field(R.string.construct_field_owner, "owner"), new Field(R.string.construct_field_id, "id"));
    }

    @Override protected String nameOf(Service r) { return r.getStdName(); }
    @Override protected String ownerOf(Service r) { return r.getOwner(); }
    @Override protected String kindLineOf(Service r) { return r.getType(); }
    @Override protected String descOf(Service r) { return r.getDesc(); }
    @Override protected Long tCddOf(Service r) { return r.gettCdd(); }
    @Override protected Float tRateOf(Service r) { return r.gettRate(); }
    @Override protected Long birthTimeOf(Service r) { return r.getBirthTime(); }
    @Override protected Long lastTimeOf(Service r) { return r.getLastTime(); }
    @Override protected Boolean activeOf(Service r) { return r.getActive(); }
    @Override protected Boolean closedOf(Service r) { return r.isClosed(); }
    @Override protected Boolean onChainOf(Service r) { return r.getOnChain(); }

    @Override protected Class<?> createActivity() { return CreateServiceActivity.class; }

    @Override
    protected Intent updateIntent(Service r) {
        return new Intent(this, UpdateServiceActivity.class).putExtra(UpdateServiceActivity.EXTRA_SERVICE_JSON, json(r));
    }

    @Override
    protected Intent rateIntent(Service r) {
        return new Intent(this, RateActivity.class).putExtra(RateActivity.EXTRA_SERVICE_JSON, json(r));
    }

    @Override
    protected Intent stopIntent(String[] ids) {
        return new Intent(this, StopServiceActivity.class).putExtra(StopServiceActivity.EXTRA_SERVICE_IDS, ids);
    }

    @Override
    protected Intent closeIntent(String[] ids) {
        return new Intent(this, CloseServiceActivity.class).putExtra(CloseServiceActivity.EXTRA_SERVICE_IDS, ids);
    }

    @Override
    protected Intent recoverIntent(String[] ids) {
        return new Intent(this, RecoverServiceActivity.class).putExtra(RecoverServiceActivity.EXTRA_SERVICE_IDS, ids);
    }
}
