# Ruby that writes a Datastar attribute is Ruby's own file, and Streamlord leaves it alone.
def card(name)
  %(<span data-text="'#{name}'"></span>)
end
