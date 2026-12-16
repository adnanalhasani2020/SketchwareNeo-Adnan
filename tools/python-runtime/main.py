from kivy.app import App
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.label import Label
from kivy.uix.button import Button


class SketchwareFixture(App):
    def build(self):
        layout = BoxLayout(orientation="vertical")
        label = Label(text="Python Android fixture")
        button = Button(text="Test event")
        button.bind(on_release=lambda *_: setattr(label, "text", "Event works"))
        layout.add_widget(label)
        layout.add_widget(button)
        return layout


if __name__ == "__main__":
    SketchwareFixture().run()
