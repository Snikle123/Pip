package com.pip.companion.shizuku;

interface IPipShizukuService {
    void destroy() = 16777114;
    String findRecentRomHint(String packageName) = 1;
    boolean grantBasicPermissions(String packageName) = 2;
}