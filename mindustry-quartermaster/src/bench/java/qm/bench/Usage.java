package qm.bench;

import mindustry.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.consumers.*;

/** Counts how often each item is needed by the content of the game. */
public final class Usage{
    public static void main(String[] args){
        Headless.run(() -> {
            Headless.loadMap("serpulo/groundZero", 1);
            for(Item i : Vars.content.items()){
                int blocks = 0, amount = 0, recipes = 0;
                for(Block b : Vars.content.blocks()){
                    if(!b.isPlaceable() || !b.environmentBuildable()) continue;
                    for(ItemStack s : b.requirements) if(s.item == i){
                        blocks++;
                        amount += s.amount;
                    }
                    for(Consume c : b.consumers) if(c instanceof ConsumeItems ci) for(ItemStack s : ci.items) if(s.item == i) recipes++;
                }
                if(i.id < 16) System.out.printf("%-16s buildable %-5b blocks %3d amount %6d recipes %d lowPriority %b%n", i.name, i.buildable, blocks, amount, recipes, i.lowPriority);
            }
        });
    }
}
