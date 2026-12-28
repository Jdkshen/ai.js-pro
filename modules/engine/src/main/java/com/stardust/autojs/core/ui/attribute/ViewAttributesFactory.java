package com.stardust.autojs.core.ui.attribute;

import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.slider.Slider;
import com.stardust.autojs.core.console.ConsoleView;
import com.stardust.autojs.core.ui.inflater.ResourceParser;
import com.stardust.autojs.core.ui.inflater.util.Colors;

import java.util.HashMap;

import androidx.appcompat.widget.Toolbar;
import androidx.cardview.widget.CardView;


public class ViewAttributesFactory {

    interface ViewAttributesCreator {
        ViewAttributes create(ResourceParser resourceParser, View view);
    }

    private static HashMap<Class<? extends View>, ViewAttributesCreator> sViewAttributesCreators = new HashMap<>();

    static {
        sViewAttributesCreators.put(ImageView.class, ImageViewAttributes::new);
        sViewAttributesCreators.put(AppBarLayout.class, AppbarAttributes::new);
        sViewAttributesCreators.put(TextView.class, TextViewAttributes::new);
        sViewAttributesCreators.put(ConsoleView.class, (parser, view) -> new ViewAttributes(parser, view) {
            @Override protected void onRegisterAttrs() {
                super.onRegisterAttrs();
                registerAttrs(new String[]{"textColor", "color"},
                        value -> ((ConsoleView) getView()).setTextColor(Colors.parse(getView(), value)));
            }
        });
        sViewAttributesCreators.put(CardView.class, CardAttributes::new);
        sViewAttributesCreators.put(FloatingActionButton.class, FabViewAttributes::new);
        // dev-1017：MaterialButton（ExtendedFAB 继承它）的 app:icon/iconTint/… + 无法 framework 应用的 style 手工解释
        sViewAttributesCreators.put(MaterialButton.class, MaterialButtonAttributes::new);
        // Material 布局里的 appcompat Toolbar / BottomNavigationView
        // （以前没人管，app:title / app:menu 被静默丢掉）
        sViewAttributesCreators.put(Toolbar.class, ToolbarAttributes::new);
        sViewAttributesCreators.put(BottomNavigationView.class, BottomNavigationViewAttributes::new);
        // task-59（对齐 P0-5）：LinearLayout 的 XML 属性补进脚本侧属性表（Pro 的 LinearLayoutAttributes）——
        // 以前 attr('orientation','vertical') 这类写法是**静默无效**的（本表没注册这个名字）。
        // 按类层级查找，所以 RadioGroup/TableLayout/TableRow 等子类也一并覆盖。
        sViewAttributesCreators.put(LinearLayout.class, LinearLayoutAttributes::new);
        sViewAttributesCreators.put(ProgressBar.class, ProgressBarAttributes::new);
        sViewAttributesCreators.put(Slider.class, SliderAttributes::new);
    }

    public static void put(Class<? extends View> clazz, ViewAttributesCreator creator) {
        sViewAttributesCreators.put(clazz, creator);
    }

    public static ViewAttributes create(ResourceParser resourceParser, View view) {
        Class viewClass = view.getClass();
        while (viewClass != null && !viewClass.equals(Object.class)) {
            ViewAttributesCreator creator = sViewAttributesCreators.get(viewClass);
            if (creator != null) {
                return creator.create(resourceParser, view);
            }
            viewClass = viewClass.getSuperclass();
        }
        return new ViewAttributes(resourceParser, view);
    }
}
