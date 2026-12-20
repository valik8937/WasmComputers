package com.example.wasmtest.component;

public enum ComponentType {
    CPU("cpu"),
    RAM("ram"),
    GPU("gpu"),
    SSD("ssd"),
    HDD("hdd"),
    FLASH_DRIVE("flash_drive"),
    BIOS_FLASH_DRIVE("bios_flash_drive"),
    RADIO("radio_card"),
    INTERNET("internet_card");

    private final String id;

    ComponentType(String id) {
        this.id = id;
    }

    /** Translation key suffix / texture name. */
    public String id() {
        return id;
    }
}
