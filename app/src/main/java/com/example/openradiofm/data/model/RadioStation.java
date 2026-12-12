package com.example.openradiofm.data.model;

public class RadioStation {
    private int freqKHz; // e.g. 96900
    private String name; // e.g. "LOS40"
    private String logoUrl; // e.g. "http://.../los40.png"
    private boolean isFavorite;
    private String pty; // e.g. "POP MUSIC"
    private String streamUrl; // saved stream address for the station

    public RadioStation(int freqKHz, String name) {
        this.freqKHz = freqKHz;
        this.name = name;
        this.logoUrl = null;
        this.isFavorite = false;
        this.pty = null;
    }

    public String getName() {
        return name;
    }

    public String getLogoUrl() {
        return logoUrl;
    }

    public boolean isFavorite() {
        return isFavorite;
    }

    public void setLogoUrl(String logoUrl) {
        this.logoUrl = logoUrl;
    }

    public String getPty() {
        return pty;
    }

    public void setPty(String pty) {
        this.pty = pty;
    }

    public String getStreamUrl() {
        return streamUrl;
    }

    public void setStreamUrl(String streamUrl) {
        this.streamUrl = streamUrl;
    }

}
