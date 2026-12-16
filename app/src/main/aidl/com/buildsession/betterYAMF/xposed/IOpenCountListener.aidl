// IOpenCountListener.aidl
package com.buildsession.betterYAMF.xposed;

// Declare any non-default types here with import statements

oneway interface IOpenCountListener {
    void onUpdate(int count);
}
