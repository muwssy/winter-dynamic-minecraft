package dev.winterdynamic;
import com.mojang.brigadier.CommandDispatcher;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import org.bukkit.command.CommandSender;
import org.bukkit.Material;
import java.lang.reflect.Proxy;
public class Winter218Regression {
 static void check(boolean v) { if(!v) throw new AssertionError(); }
 static CommandSourceStack subject(boolean admin) {
   var sender=(CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),new Class<?>[]{CommandSender.class},(p,m,a)->m.getName().equals("hasPermission")?admin:null);
   return (CommandSourceStack) Proxy.newProxyInstance(CommandSourceStack.class.getClassLoader(),new Class<?>[]{CommandSourceStack.class},(p,m,a)->m.getName().equals("getSender")?sender:null);
 }
 public static void main(String[] args) throws Exception {
   var root=WinterCommands.build(null);
   var forecast=root.getChild("forecast");
   check(forecast.canUse(subject(false)) && forecast.getCommand()!=null);
   check(!forecast.getChild("sec").canUse(subject(false)) && forecast.getChild("sec").canUse(subject(true)));
   var d=new CommandDispatcher<CommandSourceStack>();d.getRoot().addChild(root);
   check(d.getCompletionSuggestions(d.parse("winter fore",subject(false))).get().getList().stream().anyMatch(x->x.getText().equals("forecast")));
   check(d.parse("winter forecast 300",subject(false)).getReader().canRead());
   check(!d.parse("winter forecast 300",subject(true)).getReader().canRead());
   for(var plant:new Material[]{Material.SHORT_GRASS,Material.TALL_GRASS,Material.FERN,Material.WHEAT,Material.CARROTS,Material.POTATOES,Material.BEETROOTS}) {
      check(SnowManager.canCover(plant));
      check(!SnowManager.protectFormation(plant,Material.SNOW));
      org.bukkit.block.Block cell=(org.bukkit.block.Block) Proxy.newProxyInstance(org.bukkit.block.Block.class.getClassLoader(),new Class<?>[]{org.bukkit.block.Block.class},
         (q,m,args2)->m.getName().equals("getType")?plant:null);
      check(SnowManager.snowCell(cell)==cell);
   }
   check(SnowManager.logRoof(Material.OAK_LOG) && SnowManager.logRoof(Material.STRIPPED_SPRUCE_WOOD));
   check(!SnowManager.logRoof(Material.MELON_STEM) && !SnowManager.logRoof(Material.REDSTONE_WIRE));
   check(SnowManager.snowGround(Material.FARMLAND));
   for(var protectedBlock:new Material[]{Material.GRASS_BLOCK,Material.REDSTONE_WIRE,Material.TORCH,Material.CHEST,Material.STONE,Material.OAK_PLANKS,Material.DANDELION}) {
      check(!SnowManager.canCover(protectedBlock));
      check(SnowManager.protectFormation(protectedBlock,Material.SNOW));
   }
   check(!SnowManager.protectFormation(Material.AIR,Material.SNOW));
   check(!SnowManager.protectFormation(Material.SNOW,Material.SNOW));
   check(!SnowManager.protectFormation(Material.WATER,Material.ICE));
   check(SnowManager.protectFade(Material.GRASS_BLOCK,Material.DIRT,Material.SNOW));
   check(!SnowManager.protectFade(Material.GRASS_BLOCK,Material.DIRT,Material.STONE));
   check(!SnowManager.protectFade(Material.GRASS_BLOCK,Material.STONE,Material.SNOW));
   check(!SnowManager.protectFade(Material.SNOW,Material.AIR,Material.GRASS_BLOCK));
   System.out.println("Command parsing, player TAB, admin gate and snow protection regression passed");
 }
}
