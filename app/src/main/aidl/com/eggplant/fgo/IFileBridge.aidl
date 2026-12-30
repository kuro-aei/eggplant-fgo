package com.eggplant.fgo;

// Path-only privileged bridge; file bytes stay on disk to avoid Android's 1 MB Binder limit.
interface IFileBridge {
    boolean capture(String stageDirectory) = 1;
    boolean restoreSnapshot(String stageDirectory, String digests) = 2;
    boolean copyFromGame(String relativePath, String stageDirectory, String stageName) = 3;
    boolean applyStage(String stageDirectory, String manifestText) = 4;
    boolean deleteGameFiles(String relativePaths) = 5;
    boolean selectGame(String packageName) = 6;
    void destroy() = 16777114;
}
