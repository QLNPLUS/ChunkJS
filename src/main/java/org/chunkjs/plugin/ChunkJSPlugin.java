package org.chunkjs.plugin;

//? if neoforge {
/*import dev.latvian.mods.kubejs.plugin.KubeJSPlugin;
import dev.latvian.mods.kubejs.script.BindingRegistry;
*///?} else {
import dev.latvian.mods.kubejs.KubeJSPlugin;
import dev.latvian.mods.kubejs.script.BindingsEvent;
//?}
import org.chunkjs.wrapper.ChunkJSWrapper;

//? if neoforge {
/*public class ChunkJSPlugin implements KubeJSPlugin {
*///?} else {
public class ChunkJSPlugin extends KubeJSPlugin {
//?}

    @Override
//? if neoforge {
    /*public void registerBindings(BindingRegistry event) {
*///?} else {
    public void registerBindings(BindingsEvent event) {
//?}
        event.add("ChunkJS", ChunkJSWrapper.class);
    }
}
