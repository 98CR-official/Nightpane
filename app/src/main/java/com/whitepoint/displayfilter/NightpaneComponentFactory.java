package com.whitepoint.displayfilter;

import android.app.AppComponentFactory;
import android.app.Service;
import android.content.Intent;

public final class NightpaneComponentFactory extends AppComponentFactory {
    @Override
    public Service instantiateService(ClassLoader loader, String className, Intent intent)
            throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        if (NightpaneTile.COMPONENT_CLASS.equals(className)) {
            return new NightpaneTile();
        }
        return super.instantiateService(loader, className, intent);
    }
}
