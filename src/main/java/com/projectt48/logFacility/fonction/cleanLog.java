package com.projectt48.logFacility.fonction;

import java.io.IOException;
import java.util.TimerTask;

import static com.projectt48.logFacility.LogAPI.getIdApp;

public class cleanLog extends TimerTask {

    public cleanLog() {

        // TODO Auto-generated constructor stub
    }

    @Override
    public void run() {
        // on encrypt a l'aide des cles http systeme
        // only delete for this version
        logFacility.sendAndDeleteLogs(getIdApp());

    }
}
